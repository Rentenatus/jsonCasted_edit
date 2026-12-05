/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core.validation;

import de.jare.jsoncasted.editor.core.AnnotationKeys;
import de.jare.jsoncasted.editor.core.EditNode;
import de.jare.jsoncasted.editor.core.EditNodeAbstract;
import de.jare.jsoncasted.editor.core.EditNodeProperty;
import de.jare.jsoncasted.editor.core.EditTree;
import de.jare.jsoncasted.sst.dsl.DslComparatorDef;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Validator for the sortable list whitelist annotation {@code @sortableList:<field>} (sstnode-konzept.md,
 * diagnostic code {@code model.sortableList}): every whitelisted name must resolve to a comparator declaration on
 * the field ({@link EditNodeProperty#getComparatorDefs()}) - a name that resolves nowhere (typo, or only present in
 * a global registry the editor does not know) is flagged as a warning. An empty whitelist means "not sortable" and
 * is fine.
 *
 * <p>The whitelist is interpreted only in hard parse mode: {@link EditNodeProperty#getSortableList()} returns an
 * empty list while the field is unresolved (soft parse), so nothing is flagged without a model.</p>
 *
 * @author Janusch Rentenatus
 */
public class SortableListValidator implements EditTreeValidator {

    /** Diagnostic code of this validator. */
    public static final String CODE = "model.sortableList";

    @Override
    public void validate(EditTree tree, ValidationContext context) {
        walk(tree.getRoot(), context, new HashSet<>());
    }

    private static void walk(EditNode node, ValidationContext context, Set<EditNode> visited) {
        if (node == null || !visited.add(node)) {
            return;
        }
        if (node instanceof EditNodeProperty property) {
            final List<String> whitelist = property.getSortableList();
            if (!whitelist.isEmpty()) {
                final List<DslComparatorDef> defs = property.getComparatorDefs();
                for (String name : whitelist) {
                    if (defs.stream().noneMatch(d -> name.equals(d.getName()))) {
                        context.addWarning(CODE,
                                "@" + AnnotationKeys.SORTABLE_LIST + ":" + property.getName()
                                + " whitelists '" + name + "', but the field declares no comparator with that name",
                                property);
                    }
                }
            }
        }
        if (node instanceof EditNodeAbstract abs) {
            for (EditNode child : abs.getChildren()) {
                walk(child, context, visited);
            }
        }
    }
}
