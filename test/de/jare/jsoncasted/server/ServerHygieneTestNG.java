/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.testng.Assert;
import org.testng.annotations.Test;

/**
 * Hygiene rule for the backend layer (analogous to rewisp's SourceHygieneTest):
 * the {@code de.jare.jsoncasted.server} package must never import MCP classes —
 * the MCP adapter lives in the frontend (rewisp src_mcp), not here.
 */
public class ServerHygieneTestNG {

    @Test
    public void serverPackageHasNoMcpImports() throws IOException {
        Path pkg = Path.of("..", "src", "de", "jare", "jsoncasted", "server");
        Assert.assertTrue(Files.isDirectory(pkg), "server package not found at " + pkg.toAbsolutePath());
        try (Stream<Path> files = Files.walk(pkg)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String content = Files.readString(f);
                Assert.assertFalse(content.contains("io.modelcontextprotocol"),
                        "MCP import in backend package: " + f);
            }
        }
    }
}
