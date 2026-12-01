package finwallet_gateway;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

final class GatewayTls {

    private GatewayTls() {}

    static SSLContext fromPkcs12(String path, char[] password) throws Exception {
        var keys = KeyStore.getInstance("PKCS12");
        try (var source = Files.newInputStream(Path.of(path))) {
            keys.load(source, password);
        }
        var manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        manager.init(keys, password);
        var context = SSLContext.getInstance("TLS");
        context.init(manager.getKeyManagers(), null, null);
        return context;
    }
}
