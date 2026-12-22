package com.lightningpom.observability.controlplane.alert;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** The one DNS read a send makes; tests replace it to prove which addresses the policy saw. */
public interface HostResolver {

    InetAddress[] resolve(String host) throws UnknownHostException;

    static HostResolver system() {
        return InetAddress::getAllByName;
    }
}
