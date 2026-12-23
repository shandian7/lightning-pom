package com.lightningpom.platform.infra.standalone.abort;

import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.platform.tck.CommandAbortStoreTck;

/** The standalone adapter against the same rules the clustered one has to pass. */
class InMemoryCommandAbortStoreTckTest extends CommandAbortStoreTck {

    @Override
    protected CommandAbortStore freshStore() {
        return new InMemoryCommandAbortStore();
    }
}
