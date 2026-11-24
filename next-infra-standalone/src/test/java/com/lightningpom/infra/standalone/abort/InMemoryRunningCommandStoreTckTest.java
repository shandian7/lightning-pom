package com.lightningpom.infra.standalone.abort;

import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.tck.RunningCommandStoreTck;

/** The standalone mirror against the same rules the clustered one has to pass. */
class InMemoryRunningCommandStoreTckTest extends RunningCommandStoreTck {

    @Override
    protected RunningCommandStore freshStore() {
        return new InMemoryRunningCommandStore();
    }
}
