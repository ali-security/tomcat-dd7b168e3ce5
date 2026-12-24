/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.apache.tomcat.websocket.server;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.unittest.TesterServletContext;

/*
 * Tests that WebSocket write timeouts are not lost when two writes share the same timeout expiry or when the timeout
 * expiry of a registered write changes.
 */
public class TestWsWriteTimeout {

    @Test
    public void testSameTimeoutExpiry() throws Exception {
        WsServerContainer sc = new WsServerContainer(new TesterServletContext());
        WsWriteTimeout wsWriteTimeout = sc.getTimeout();

        long now = System.currentTimeMillis();
        TesterEndpoint endpoint1 = new TesterEndpoint(sc, now + 60000);
        TesterEndpoint endpoint2 = new TesterEndpoint(sc, now + 60000);
        try {
            wsWriteTimeout.register(endpoint1);
            wsWriteTimeout.register(endpoint2);

            // Both writes time out at the same time
            endpoint1.setTimeoutExpiry(now - 1000);
            endpoint2.setTimeoutExpiry(now - 1000);

            process(wsWriteTimeout, endpoint1, endpoint2);

            Assert.assertTrue(endpoint1.isTimedOut());
            Assert.assertTrue(endpoint2.isTimedOut());
        } finally {
            wsWriteTimeout.unregister(endpoint1);
            wsWriteTimeout.unregister(endpoint2);
        }
    }


    @Test
    public void testTimeoutExpiryChangedAfterRegistration() throws Exception {
        WsServerContainer sc = new WsServerContainer(new TesterServletContext());
        WsWriteTimeout wsWriteTimeout = sc.getTimeout();

        long now = System.currentTimeMillis();
        TesterEndpoint endpoint1 = new TesterEndpoint(sc, now + 10000);
        TesterEndpoint endpoint2 = new TesterEndpoint(sc, now + 20000);
        try {
            wsWriteTimeout.register(endpoint1);
            wsWriteTimeout.register(endpoint2);

            // A new write extends the expiry of the first endpoint while the second endpoint times out
            endpoint1.setTimeoutExpiry(now + 60000);
            endpoint2.setTimeoutExpiry(now - 1000);

            process(wsWriteTimeout, endpoint2);

            Assert.assertFalse(endpoint1.isTimedOut());
            Assert.assertTrue(endpoint2.isTimedOut());
        } finally {
            wsWriteTimeout.unregister(endpoint1);
            wsWriteTimeout.unregister(endpoint2);
        }
    }


    @Test
    public void testUnregisterAfterTimeoutExpiryChanged() throws Exception {
        WsServerContainer sc = new WsServerContainer(new TesterServletContext());
        WsWriteTimeout wsWriteTimeout = sc.getTimeout();

        long now = System.currentTimeMillis();
        TesterEndpoint endpoint1 = new TesterEndpoint(sc, now + 10000);
        TesterEndpoint endpoint2 = new TesterEndpoint(sc, now + 20000);
        try {
            wsWriteTimeout.register(endpoint1);
            wsWriteTimeout.register(endpoint2);

            // The expiry of the second endpoint changes and then its write completes
            endpoint2.setTimeoutExpiry(now + 5000);
            wsWriteTimeout.unregister(endpoint2);

            // Both expiries are now in the past but only the first endpoint is still registered
            endpoint1.setTimeoutExpiry(now - 1000);
            endpoint2.setTimeoutExpiry(now - 2000);

            process(wsWriteTimeout, endpoint1);

            Assert.assertTrue(endpoint1.isTimedOut());
            Assert.assertFalse(endpoint2.isTimedOut());
        } finally {
            wsWriteTimeout.unregister(endpoint1);
            wsWriteTimeout.unregister(endpoint2);
        }
    }


    @Test
    public void testTimeoutAfterWriteCompleted() {
        WsServerContainer sc = new WsServerContainer(new TesterServletContext());

        // No write in progress (e.g. the write completed concurrently with the timeout check)
        WsRemoteEndpointImplServer endpoint = new WsRemoteEndpointImplServer(null, null, sc, null);

        // Must be a NO-OP. Any attempt to close the endpoint would fail as there is no session nor socket.
        endpoint.onTimeout(false, System.currentTimeMillis() + 60000);
    }


    private static void process(WsWriteTimeout wsWriteTimeout, TesterEndpoint... endpoints)
            throws InterruptedException {
        // The background thread may also be processing timeouts so allow for a few attempts
        int count = 0;
        while (count < 10 && !allTimedOut(endpoints)) {
            wsWriteTimeout.backgroundProcess();
            if (!allTimedOut(endpoints)) {
                Thread.sleep(100);
            }
            count++;
        }
    }


    private static boolean allTimedOut(TesterEndpoint... endpoints) {
        for (TesterEndpoint endpoint : endpoints) {
            if (!endpoint.isTimedOut()) {
                return false;
            }
        }
        return true;
    }


    private static class TesterEndpoint extends WsRemoteEndpointImplServer {

        private final WsWriteTimeout writeTimeout;
        private volatile long expiry;
        private volatile boolean timedOut = false;

        TesterEndpoint(WsServerContainer serverContainer, long expiry) {
            super(null, null, serverContainer, null);
            this.writeTimeout = serverContainer.getTimeout();
            this.expiry = expiry;
        }

        void setTimeoutExpiry(long expiry) {
            this.expiry = expiry;
        }

        boolean isTimedOut() {
            return timedOut;
        }

        @Override
        protected long getTimeoutExpiry() {
            return expiry;
        }

        @Override
        protected synchronized void onTimeout(boolean useDispatch, long now) {
            if (expiry < now) {
                timedOut = true;
                writeTimeout.unregister(this);
            }
        }
    }
}
