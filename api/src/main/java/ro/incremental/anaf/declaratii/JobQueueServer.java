package ro.incremental.anaf.declaratii;

/**
 * Created by Alex Proca <alex.proca@gmail.com> on 18/03/16.
 */
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.ee11.servlet.ServletContextHandler;
import org.eclipse.jetty.ee11.servlet.ServletHolder;
import org.glassfish.jersey.servlet.ServletContainer;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.glassfish.jersey.server.ResourceConfig;
import jakarta.servlet.Servlet;

public class JobQueueServer {

    public static void main(String[] args) throws Exception {

        int portNumber = 5000;
        String port = System.getenv("PORT");
        if(port != null) {
            portNumber = Integer.parseInt(port);
        }

        ServletContextHandler context = new ServletContextHandler(ServletContextHandler.NO_SESSIONS);
        context.setContextPath("/");

        // Listen on this machine only unless HOST says otherwise (the container sets HOST=0.0.0.0).
        String host = System.getenv("HOST");
        if (host == null || host.isEmpty()) {
            host = "127.0.0.1";
        }
        Server jettyServer = new Server();
        jettyServer.addConnector(connector(jettyServer, host, portNumber));
        jettyServer.setHandler(context);
        warnIfExposed(host);

        // Create ResourceConfig
        ResourceConfig config = new ResourceConfig();
        // Registered by name: no package scanning of class files newer than the scanner knows.
        config.register(ValidateWebService.class);
        config.register(FormsWebService.class);
        config.register(SignWebService.class);
        config.register(AccessFilter.class);
        config.register(CORSFilter.class);
        config.register(JSONUnmarshaller.class);
        config.register(MultiPartFeature.class);

        // Create ServletContainer with ResourceConfig and cast to Servlet
        Servlet servletContainer = new ServletContainer(config);
        ServletHolder jerseyServlet = new ServletHolder(servletContainer);
        context.addServlet(jerseyServlet, "/*");

        try {
            jettyServer.start();
            System.out.println("declaratii-anaf listening on " + (TLS_KEYSTORE != null ? "https" : "http") + "://" + host + ":" + portNumber
                    + (AccessFilter.TOKEN != null ? " (bearer token " + (AccessFilter.TOKEN_FOR_ALL ? "for every call" : "for calls from other machines") + ")" : ""));
            jettyServer.join();
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            jettyServer.destroy();
        }
    }

    // HTTPS when ANAF_TLS_KEYSTORE names a PKCS#12 or JKS keystore (password in ANAF_TLS_PASSWORD).
    private static final String TLS_KEYSTORE = System.getenv("ANAF_TLS_KEYSTORE");

    private static org.eclipse.jetty.server.ServerConnector connector(Server server, String host, int port) {
        org.eclipse.jetty.server.ServerConnector c;
        if (TLS_KEYSTORE != null && !TLS_KEYSTORE.isEmpty()) {
            org.eclipse.jetty.util.ssl.SslContextFactory.Server ssl = new org.eclipse.jetty.util.ssl.SslContextFactory.Server();
            ssl.setKeyStorePath(TLS_KEYSTORE);
            String password = System.getenv("ANAF_TLS_PASSWORD");
            if (password != null) ssl.setKeyStorePassword(password);
            org.eclipse.jetty.server.HttpConfiguration https = new org.eclipse.jetty.server.HttpConfiguration();
            https.addCustomizer(new org.eclipse.jetty.server.SecureRequestCustomizer(false));
            c = new org.eclipse.jetty.server.ServerConnector(server,
                    new org.eclipse.jetty.server.SslConnectionFactory(ssl, "http/1.1"),
                    new org.eclipse.jetty.server.HttpConnectionFactory(https));
        } else {
            c = new org.eclipse.jetty.server.ServerConnector(server);
        }
        c.setHost(host);
        c.setPort(port);
        return c;
    }

    private static void warnIfExposed(String host) {
        boolean local;
        try {
            local = java.net.InetAddress.getByName(host).isLoopbackAddress();
        } catch (Exception e) {
            local = false;
        }
        if (local) return;
        if (AccessFilter.TOKEN == null) {
            System.err.println("WARNING: listening on " + host + " without ANAF_TOKEN: anyone who reaches this port can validate "
                    + "and create PDFs; signing from other machines is refused until ANAF_TOKEN is set.");
        }
        if (TLS_KEYSTORE == null || TLS_KEYSTORE.isEmpty()) {
            System.err.println("WARNING: listening on " + host + " over plain HTTP: the bearer token and the card PIN cross the "
                    + "network in clear. Set ANAF_TLS_KEYSTORE, or reach the service through an SSH tunnel or a VPN.");
        }
    }

}