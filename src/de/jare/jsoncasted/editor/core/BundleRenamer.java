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
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Renames ONE item of a bundle (feature: bundle item rename): the provider synonym and, optionally,
 * the resource file path. All references inside every bundle file are rewritten on disk
 * ({@code _woodLink} prefixes and {@code _woodProviders} synonym/filename pairs - the same text
 * rewrite as {@link BundleDuplicator}), the file is moved when a new path is given, and the open
 * session is relabeled ({@link EditBundle#relabelSynonym}, provider name and link namespace of the
 * tree). The main item is not renamable ({@code this::}/{@code self::} address the own file and stay).
 *
 * @author Janusch Rentenatus
 */
public final class BundleRenamer {

    private BundleRenamer() {
        // utility class, no instances
    }

    /**
     * Lists the files of the bundle that carry references: the main file plus every provider
     * resource file, deduplicated, main first.
     *
     * @param source the open source bundle, not null
     * @return the absolute file paths, never null
     * @throws JsonParseException kept for signature compatibility with the bundle getters
     */
    public static List<String> fileList(EditBundle source) throws JsonParseException {
        Objects.requireNonNull(source, "source must not be null");
        final List<String> files = new ArrayList<>();
        final Set<String> seen = new LinkedHashSet<>();
        final EditTree main = source.getMainTree();
        if (main.getOriginFile() != null) {
            seen.add(canonicalOf(main.getOriginFile()));
            files.add(main.getOriginFile());
        }
        for (String synonym : source.getAllSynonyms()) {
            final EditTree tree = source.findBySynonym(synonym);
            if (tree == null || tree == main || tree.getOriginFile() == null) {
                continue;
            }
            if (seen.add(canonicalOf(tree.getOriginFile()))) {
                files.add(tree.getOriginFile());
            }
        }
        return files;
    }

    /**
     * Renames one provider item of the bundle: rewrites the references in all bundle files, moves
     * the resource file when {@code newPath} is given, and relabels the open session.
     *
     * @param source the open source bundle, not null
     * @param oldSynonym the provider synonym to rename, not null
     * @param newSynonym the new synonym, not blank, not already taken
     * @param newPath the new full file path, or null/blank to keep the file where it is
     * @throws IOException if a file cannot be read, written or moved
     * @throws JsonParseException kept for signature compatibility
     * @throws IllegalArgumentException when the synonym is unknown, is the main item, or the new
     * name is blank/taken
     */
    public static void rename(EditBundle source, String oldSynonym, String newSynonym, String newPath)
            throws IOException, JsonParseException {
        Objects.requireNonNull(source, "source must not be null");
        Objects.requireNonNull(oldSynonym, "oldSynonym must not be null");
        if (newSynonym == null || newSynonym.isBlank()) {
            throw new IllegalArgumentException("the new name must not be blank");
        }
        if (oldSynonym.equals(newSynonym) && (newPath == null || newPath.isBlank())) {
            return; // nothing to do
        }
        final EditTree tree = source.findBySynonym(oldSynonym);
        if (tree == null) {
            throw new IllegalArgumentException("unknown bundle item: " + oldSynonym);
        }
        if (tree == source.getMainTree()) {
            throw new IllegalArgumentException("the bundle main item cannot be renamed (this::/self:: stay)");
        }
        if (!oldSynonym.equals(newSynonym) && source.findBySynonym(newSynonym) != null) {
            throw new IllegalArgumentException("the name is already taken: " + newSynonym);
        }
        final String oldPath = tree.getOriginFile();
        final String targetPath = newPath == null || newPath.isBlank() ? null : newPath;

        final Map<String, String> synonymMap = new LinkedHashMap<>();
        synonymMap.put(oldSynonym, newSynonym);
        final Map<String, String> pathMap = new LinkedHashMap<>();
        if (targetPath != null && oldPath != null) {
            pathMap.put(canonicalOf(oldPath), targetPath);
        }
        for (String file : fileList(source)) {
            final String text = Files.readString(new File(file).toPath(), StandardCharsets.UTF_8);
            Files.writeString(new File(file).toPath(),
                    BundleDuplicator.rewriteText(text, synonymMap, pathMap), StandardCharsets.UTF_8);
        }
        if (targetPath != null && oldPath != null && !canonicalOf(oldPath).equals(canonicalOf(targetPath))) {
            final File target = new File(targetPath);
            final File parent = target.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("cannot create directory " + parent);
            }
            if (target.exists()) {
                throw new IOException("target file already exists: " + targetPath);
            }
            Files.move(new File(oldPath).toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        // session relabel: registration, provider name and the tree's own link namespace
        source.relabelSynonym(oldSynonym, newSynonym);
        tree.setProviderName(newSynonym);
        relabelLinkingSet(tree, oldSynonym, newSynonym);
    }

    /**
     * Relabels the tree's own link namespace: provider name and the qualified keys of the
     * object-id and link maps ({@code dep::5} becomes {@code dep2::5}).
     */
    private static void relabelLinkingSet(EditTree tree, String oldSynonym, String newSynonym) {
        final EditLinkingSet set = tree.getLinkingSet();
        if (set == null) {
            return;
        }
        set.setProviderName(newSynonym);
        set.setObjectIdMap(rekeyed(set.getObjectIdMap(), oldSynonym, newSynonym));
        set.setLinkMap(rekeyed(set.getLinkMap(), oldSynonym, newSynonym));
    }

    private static Map<String, EditNodeAbstract> rekeyed(Map<String, EditNodeAbstract> map,
            String oldSynonym, String newSynonym) {
        final String prefix = oldSynonym + JsonTerms.COLONCOLON;
        final String newPrefix = newSynonym + JsonTerms.COLONCOLON;
        final Map<String, EditNodeAbstract> out = new LinkedHashMap<>();
        for (Map.Entry<String, EditNodeAbstract> e : map.entrySet()) {
            final String key = e.getKey();
            out.put(key != null && key.startsWith(prefix) ? newPrefix + key.substring(prefix.length()) : key,
                    e.getValue());
        }
        return out;
    }

    private static String canonicalOf(String filename) {
        try {
            return new File(filename).getCanonicalPath();
        } catch (IOException ex) {
            return new File(filename).getAbsolutePath();
        }
    }
}
