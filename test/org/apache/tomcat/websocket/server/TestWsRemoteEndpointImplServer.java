/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.tomcat.websocket.server;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.net.SocketWrapperBase;
import org.apache.tomcat.websocket.Constants;
import org.easymock.EasyMock;

public class TestWsRemoteEndpointImplServer {

    /*
     * When a close message is sent while another message part is still being written, the container thread releases
     * the socket lock and waits for the in-progress write to complete. That wait must not busy-spin (excessive CPU
     * usage) until the write completes or the blocking send timeout expires.
     */
    @Test
    public void testCloseWaitForMessagePartInProgressDoesNotSpin() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        AtomicInteger waitIterations = new AtomicInteger();

        SocketWrapperBase<?> socketWrapper = EasyMock.createNiceMock(SocketWrapperBase.class);
        EasyMock.expect(socketWrapper.getLock()).andReturn(lock).anyTimes();
        // Called once per iteration of the wait loop to release control of the processor
        socketWrapper.setCurrentProcessor(EasyMock.anyObject());
        EasyMock.expectLastCall().andAnswer(() -> {
            waitIterations.incrementAndGet();
            return null;
        }).anyTimes();
        EasyMock.replay(socketWrapper);

        WsServerContainer serverContainer = EasyMock.createNiceMock(WsServerContainer.class);
        EasyMock.replay(serverContainer);

        WsRemoteEndpointImplServer wsRemoteEndpointServer =
                new WsRemoteEndpointImplServer(socketWrapper, null, serverContainer, null);

        // Simulate a message part write that is in progress and does not complete
        Assert.assertTrue(wsRemoteEndpointServer.acquireMessagePartInProgressSemaphore(Constants.OPCODE_TEXT,
                System.currentTimeMillis() + 1000));

        // Simulate the container thread processing a socket event (it holds the socket lock) sending a close message
        lock.lock();
        try {
            long start = System.currentTimeMillis();
            boolean acquired = wsRemoteEndpointServer.acquireMessagePartInProgressSemaphore(Constants.OPCODE_CLOSE,
                    start + 1000);
            long elapsed = System.currentTimeMillis() - start;

            Assert.assertFalse(acquired);
            // The wait must last until the timeout expires
            Assert.assertTrue("Wait ended after [" + elapsed + "] ms", elapsed >= 1000);
            // The socket lock must have been re-obtained by this thread
            Assert.assertTrue(lock.isHeldByCurrentThread());
            Assert.assertEquals(1, lock.getHoldCount());
            // Busy-spinning would result in a very large number of iterations
            Assert.assertTrue("Wait loop iterated [" + waitIterations.get() + "] times in [" + elapsed + "] ms",
                    waitIterations.get() > 0 && waitIterations.get() < 100);
        } finally {
            lock.unlock();
        }
    }
}
