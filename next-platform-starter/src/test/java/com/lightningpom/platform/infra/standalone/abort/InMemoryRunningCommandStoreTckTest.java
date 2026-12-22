package com.lightningpom.platform.infra.standalone.abort;

import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.platform.tck.RunningCommandStoreTck;

/** The standalone mirror against the same rules the clustered one has to pass. */
class InMemoryRunningCommandStoreTckTest extends RunningCommandStoreTck {

    @Override
    protected RunningCommandStore freshStore() {
        return new InMemoryRunningCommandStore();
    }
}
