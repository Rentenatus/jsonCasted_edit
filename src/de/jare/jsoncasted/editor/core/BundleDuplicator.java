/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which
 * accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.jsoncasted.io.JsonParseException;
import de.jare.jsoncasted.lang.JsonTerms;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Duplicates a whole bundle session to new files (feature: bundle duplicate, the edit-layer support
 * behind the WoodJsonJack dialog): {@link #plan(EditBundle)} lists every resource of the source
 * bundle - the main file first, then the provider resources - each with its source path and a
 * suggested new name/path. {@link #duplicate(EditBundle, List)} then copies the selected files
 * byte-wise and rewrites ALL cross references inside the copies, so the new bundle is
 * self-contained:
 *
 * <ul>
 * <li>{@code _woodLink} values with a copied provider prefix ({@code dep::5}) are rerouted to the
 * new synonym ({@code dep2::5}); {@code this::}/{@code self::} stay untouched - they address the
 * own file.</li>
 * <li>{@code _woodProviders} entries get the new synonym and the new (escaped) file path of copied
 * resources.</li>
 * </ul>
 *
 * <p>The rewrite runs on the raw file text (the wood keys are reserved, the provider box is a flat
 * object list), not on the edit tree - the edit layer filters {@code _woodProviders} out of the
 * node tree and would lose it on write. The source files are only read, never modified. The new
 * bundle is opened with {@link EditBundle#open(File)} on the new main file and returned; the
 * caller owns it (close it when done). v1 does not touch {@code _woodModel} description paths -
 * a description file next to the main file keeps its relative name; external description files
 * are not bundle resources and stay as they are.</p>
 *
 * @author Janusch Rentenatus
 */
public final class BundleDuplicator {

    /**
     * One row of the duplicate plan: one resource of the source bundle.
     *
     * @param synonym the provider synonym of the resource (the main file answers to its main synonym)
     * @param main true for the bundle's main file - always copied, not uncheckable in the dialog
     * @param sourcePath the absolute source file path, or null when unknown
     * @param newName the suggested new synonym (editable in the dialog)
     * @param newPath the suggested new file path (editable in the dialog)
     * @param copy whether the resource is copied
     */
    public record Entry(String synonym, boolean main, String sourcePath,
            String newName, String newPath, boolean copy) {
    }

    private static final Pattern LINK = Pattern.compile("\"_woodLink\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern PROVIDERS_BLOCK = Pattern.compile("\"_woodProviders\"\\s*:\\s*\\[");
    private static final Pattern SYNONYM = Pattern.compile("\"synonym\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern FILENAME = Pattern.compile("\"filename\"\\s*:\\s*\"([^\"]+)\"");

    private BundleDuplicator() {
        // utility class, no instances
    }

    /**
     * Builds the duplicate plan of a source bundle: the main file first (always copy, main flag),
     * then every provider synonym of the session with a {@code -copy} suffix suggestion for name
     * and path.
     *
     * @param source the open source bundle, not null
     * @return the plan entries, main first, never null
     * @throws JsonParseException kept for signature compatibility with the bundle getters
     */
    public static List<Entry> plan(EditBundle source) throws JsonParseException {
        Objects.requireNonNull(source, "source must not be null");
        final List<Entry> entries = new ArrayList<>();
        final EditTree main = source.getMainTree();
        final String mainSynonym = main.getProviderName() != null
                ? main.getProviderName() : JsonTerms.THIS_SYNONYM;
        entries.add(new Entry(mainSynonym, true, main.getOriginFile(),
                mainSynonym, defaultPath(main.getOriginFile()), true));
        for (String synonym : source.getAllSynonyms()) {
            final EditTree tree = source.findBySynonym(synonym);
            if (tree == null || tree == main) {
                continue; // the main tree is already the first entry
            }
            entries.add(new Entry(synonym, false, tree.getOriginFile(),
                    synonym + "-copy", defaultPath(tree.getOriginFile()), true));
        }
        return entries;
    }

    /**
     * Duplicates the selected entries of the source bundle: copies each selected file to its new
     * path with all cross references rewritten, then opens and returns the new bundle on the new
     * main file. The main entry must be present and selected.
     *
     * @param source the open source bundle, not null
     * @param entries the plan rows (edited names/paths/selection), not null
     * @return the opened duplicate bundle - the caller owns it
     * @throws IOException if a file cannot be read or written
     * @throws JsonParseException if the new bundle cannot be parsed
     * @throws IllegalArgumentException when the main entry is missing or not selected
     */
    public static EditBundle duplicate(EditBundle source, List<Entry> entries)
            throws IOException, JsonParseException {
        Objects.requireNonNull(source, "source must not be null");
        Objects.requireNonNull(entries, "entries must not be null");
        final Map<String, String> synonymMap = new LinkedHashMap<>();
        final Map<String, String> pathMap = new HashMap<>();
        Entry mainEntry = null;
        for (Entry e : entries) {
            if (e.main()) {
                mainEntry = e;
            }
            if (!e.copy()) {
                continue;
            }
            synonymMap.put(e.synonym(), e.newName());
            if (e.sourcePath() != null && e.newPath() != null) {
                pathMap.put(canonicalOf(e.sourcePath()), e.newPath());
            }
        }
        if (mainEntry == null || !mainEntry.copy()) {
            throw new IllegalArgumentException("the bundle main file must be part of the duplicate");
        }
        for (Entry e : entries) {
            if (!e.copy()) {
                continue;
            }
            if (e.sourcePath() == null || e.newPath() == null || e.newPath().isBlank()) {
                throw new IOException("no source/target path for synonym " + e.synonym());
            }
            final String text = Files.readString(new File(e.sourcePath()).toPath(), StandardCharsets.UTF_8);
            final String rewritten = rewriteText(text, synonymMap, pathMap);
            final File target = new File(e.newPath());
            final File parent = target.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("cannot create directory " + parent);
            }
            Files.writeString(target.toPath(), rewritten, StandardCharsets.UTF_8);
        }
        return EditBundle.open(new File(mainEntry.newPath()));
    }

    /**
     * Rewrites the cross references of one raw wood-JSON text: {@code _woodLink} provider prefixes
     * and, inside the {@code _woodProviders} block, the {@code synonym} and {@code filename} pairs.
     */
    static String rewriteText(String json, Map<String, String> synonymMap, Map<String, String> pathMap) {
        String out = remapLinks(json, synonymMap);
        out = remapProviders(out, synonymMap, pathMap);
        return out;
    }

    private static String remapLinks(String json, Map<String, String> synonymMap) {
        final Matcher m = LINK.matcher(json);
        final StringBuilder sb = new StringBuilder();
        while (m.find()) {
            final String value = m.group(1);
            final int cut = value.indexOf(JsonTerms.COLONCOLON);
            String replacement = value;
            if (cut > 0) {
                final String neu = synonymMap.get(value.substring(0, cut));
                if (neu != null) {
                    replacement = neu + JsonTerms.COLONCOLON + value.substring(cut + 2);
                }
            }
            m.appendReplacement(sb,
                    Matcher.quoteReplacement("\"_woodLink\": \"" + replacement + "\""));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String remapProviders(String json, Map<String, String> synonymMap,
            Map<String, String> pathMap) {
        final Matcher block = PROVIDERS_BLOCK.matcher(json);
        if (!block.find()) {
            return json;
        }
        int depth = 1;
        int i = block.end();
        while (i < json.length() && depth > 0) {
            final char c = json.charAt(i);
            if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
            }
            i++;
        }
        if (depth != 0) {
            return json; // unbalanced - leave untouched
        }
        final String inner = json.substring(block.end(), i - 1);
        final String rewritten = remapInProviderBlock(inner, synonymMap, pathMap);
        return json.substring(0, block.end()) + rewritten + json.substring(i - 1);
    }

    private static String remapInProviderBlock(String block, Map<String, String> synonymMap,
            Map<String, String> pathMap) {
        String out = remapGroup(block, SYNONYM, value -> {
            final String neu = synonymMap.get(value);
            return neu != null ? neu : value;
        });
        out = remapGroup(out, FILENAME, value -> {
            final String neu = pathMap.get(canonicalOf(unescapeJson(value)));
            return neu != null ? escapeJson(neu) : value;
        });
        return out;
    }

    private static String remapGroup(String text, Pattern pattern,
            java.util.function.Function<String, String> remap) {
        final Matcher m = pattern.matcher(text);
        final StringBuilder sb = new StringBuilder();
        while (m.find()) {
            final String key = m.group(1);
            final String replacement = remap.apply(key);
            final String prefix = text.substring(m.start(), m.start(1));
            final String suffix = text.substring(m.end(1), m.end());
            m.appendReplacement(sb, Matcher.quoteReplacement(prefix + replacement + suffix));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String unescapeJson(String value) {
        return value.replace("\\\\", "\\").replace("\\\"", "\"");
    }

    private static String escapeJson(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String defaultPath(String sourcePath) {
        if (sourcePath == null) {
            return null;
        }
        final File file = new File(sourcePath);
        final String name = file.getName();
        final int dot = name.lastIndexOf('.');
        final String base = dot > 0 ? name.substring(0, dot) : name;
        final String ext = dot > 0 ? name.substring(dot) : "";
        final File parent = file.getParentFile();
        return new File(parent != null ? parent : new File("."), base + "-copy" + ext).getPath();
    }

    private static String canonicalOf(String filename) {
        try {
            return new File(filename).getCanonicalPath();
        } catch (IOException ex) {
            return new File(filename).getAbsolutePath();
        }
    }
}
