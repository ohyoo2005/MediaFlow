package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;

/** Publishes the TXT record that proves control of a domain (DNS-01). */
public interface DnsProvider {

    interface Published {
        void remove() throws IOException, InterruptedException;
    }

    Published publish(String name, String value) throws IOException, InterruptedException;
}
