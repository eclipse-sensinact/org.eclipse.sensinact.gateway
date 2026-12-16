/*********************************************************************
* Copyright (c) 2022 Contributors to the Eclipse Foundation.
*
* This program and the accompanying materials are made
* available under the terms of the Eclipse Public License 2.0
* which is available at https://www.eclipse.org/legal/epl-2.0/
*
* SPDX-License-Identifier: EPL-2.0
*
* Contributors:
*   Kentyou - initial implementation
**********************************************************************/
package org.eclipse.sensinact.gateway.feature.integration.jakartarest;

import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Paths;

import org.eclipse.sensinact.gateway.feature.integration.jakartarest.resource.Resource;
import org.eclipse.sensinact.gateway.feature.utilities.test.ServerProcessHandler;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.ops4j.pax.tinybundles.core.TinyBundles;
import org.osgi.framework.Constants;

class RestWhiteboardIntegrationTest {

    private static ServerProcessHandler server = new ServerProcessHandler();

    @BeforeAll
    static void startServer() throws Exception {

        server.startSensinact();

        try (InputStream is = TinyBundles.bundle()
                .symbolicName("org.eclipse.sensinact.gateway.feature.integration.jakartarest").add(Resource.class)
                .set(Constants.BUNDLE_VERSION, "0.0.1").set("-noee", "true").build(TinyBundles.withBnd())) {
            Files.copy(is, Paths.get("target/it/test.jar"), REPLACE_EXISTING);

            server.awaitShellCommands();
            server.write("\nb = install file:target/it/test.jar\n");
            // Slightly odd, but the previous output is "Bundle ID: <id>"
            server.write("\nstart ($b substring 11)\n");
        }
    }

    @AfterAll
    static void stopServer() throws Exception {
        server.stopSensinact();
    }

    @Test
    void testHttp() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:8082/test")).GET().build();

        HttpResponse<String> response = server.awaitResponse(request, r -> 200 == r.statusCode());
        assertEquals("Hello World", response.body());

        request = HttpRequest.newBuilder(URI.create("http://localhost:8082/test"))
                .POST(BodyPublishers.ofString("foobar")).build();
        response = server.awaitResponse(request, r -> 200 == r.statusCode());
        assertEquals("Hello foobar", response.body());
    }
}
