package io.github.ohyoo2005.mediaflow.server;

import org.apache.catalina.connector.Connector;
import org.springframework.boot.tomcat.TomcatConnectorCustomizer;
import org.springframework.stereotype.Component;

/** Keeps hold of Tomcat's first connector, through which further ones can be added while running. */
@Component
class PrimaryConnector implements TomcatConnectorCustomizer {

    private volatile Connector connector;

    @Override
    public void customize(Connector connector) {
        this.connector = connector;
    }

    Connector get() {
        return connector;
    }
}
