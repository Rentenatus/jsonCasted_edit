/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.jsoncasted.lang.JsonNodeType;
import de.jare.jsoncasted.model.JsonCollectionType;
import de.jare.jsoncasted.model.JsonTypeOrigin;
import de.jare.jsoncasted.model.descriptor.JsonFieldDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonModelDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import java.util.List;
import static org.testng.Assert.*;
import org.testng.annotations.Test;

/**
 * F6 (dependent-models.md §11): the hard edit advisor offers a field of an EXTERNAL type only as a reference/link
 * proposal, and a field of a DEEP_EXTERNAL type not at all (purely structural).
 *
 * @author Janusch Rentenatus
 */
public class HardEditAdvisorExternalNGTest {

    private static JsonModelDescriptor descriptor() {
        final JsonModelDescriptor desc = new JsonModelDescriptor("m");
        final JsonTypeDescriptor own = new JsonTypeDescriptor("Own").withNodeType(JsonNodeType.OBJECT);
        own.addField(new JsonFieldDescriptor("ext", "Ext", JsonCollectionType.NONE, true, false, null, null));
        own.addField(new JsonFieldDescriptor("deep", "Deep", JsonCollectionType.NONE, true, false, null, null));
        desc.addType(own);
        desc.addType(new JsonTypeDescriptor("Ext").withNodeType(JsonNodeType.OBJECT)
                .withOrigin(JsonTypeOrigin.EXTERNAL));
        desc.addType(new JsonTypeDescriptor("Deep").withNodeType(JsonNodeType.OBJECT)
                .withOrigin(JsonTypeOrigin.DEEP_EXTERNAL));
        return desc;
    }

    @Test
    public void testDeepExternalFieldIsNotOffered() {
        final JsonModelDescriptor desc = descriptor();
        final EditNodeObject owner = new EditNodeObject("o");
        owner.setJsonType(desc.getType("Own"));

        final List<String> labels = HardEditAdvisor.permissibleChildren(owner, desc).stream()
                .map(HardEditAdvisor.ChildProposal::getLabel).toList();

        assertTrue(labels.contains("ext: Ext"), "EXTERNAL field is offered as reference proposal: " + labels);
        assertFalse(labels.stream().anyMatch(l -> l.startsWith("deep")),
                "DEEP_EXTERNAL field must not be offered at all: " + labels);
    }
}
