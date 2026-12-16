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
package org.eclipse.sensinact.gateway.feature.integration.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.file.Path;

import org.eclipse.sensinact.gateway.feature.utilities.test.ServerProcessHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public class CoreFeatureTest {

    private static ServerProcessHandler server = new ServerProcessHandler();

    @BeforeEach
    void startServer() throws Exception {
        server.startSensinact();
    }

    @AfterEach
    void stopServer() throws Exception {
        server.stopSensinact(true);
    }

    @Test
    void checkAllResolved() throws Exception {
        String bundles = server.awaitShellCommands();
        assertFalse(bundles.contains("Installed"), "Some bundles were not resolved:\n" + bundles);

        assertEquals(44, bundles.lines().filter(line -> line.matches(" *\\d+\\|.*")).count());

        checkTypedEventHistoryDisabled();
    }

    // Not a separate test: a second server boot in the same run is unreliable
    private void checkTypedEventHistoryDisabled() throws Exception {
        // The launcher merges the feature configurations into the configuration file
        JsonNode busConfig = JsonMapper.builder().build()
                .readTree(Path.of("src/it/resources/config/configuration.json").toFile())
                .get("org.apache.aries.typedevent.bus");

        assertNotNull(busConfig, "No Typed Event Bus configuration");
        assertFalse(busConfig.get("event.history.enable.at.start").asBoolean(true),
                "The Typed Event history should be disabled by default");
    }
}
