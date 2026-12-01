package com.page24.backend.intake;

import com.page24.backend.allergy.AllergyText;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.util.ArrayList;
import java.util.List;

/**
 * Reads {@code /CareOrderRequest/AllergyInformation} of a PharmaCorp order.
 *
 * <p>The partner format only shows an empty list, so the list entries are an assumption: either
 * {@code <Allergy>Penicillin</Allergy>} or {@code <Allergy><AllergenName/><Reaction/></Allergy>}. Whatever else is
 * there is not dropped silently: it is recorded as "Known allergies, not specified". "No known allergies" is stored
 * only when the flag is false and the list is present and completely empty.
 */
final class PharmaCorpAllergies {

    private final List<String> entries = new ArrayList<>();
    private boolean unreadable;
    private boolean listPresent;
    private Boolean hasKnownAllergies;

    private PharmaCorpAllergies() {
    }

    /** The value for the patient's allergy field; null when the order says nothing about allergies. */
    static String read(Document document) {
        PharmaCorpAllergies result = new PharmaCorpAllergies();
        boolean sectionPresent = false;
        for (Element section : childElements(document.getDocumentElement())) {
            if ("AllergyInformation".equals(section.getTagName())) {
                sectionPresent = true;
                result.readSection(section);
            }
        }
        return sectionPresent ? result.value() : null;
    }

    private String value() {
        if (!entries.isEmpty()) {
            if (unreadable) {
                entries.add(AllergyText.UNSPECIFIED);
            }
            return AllergyText.join(entries);
        }
        if (unreadable || Boolean.TRUE.equals(hasKnownAllergies)) {
            return AllergyText.UNSPECIFIED;
        }
        return Boolean.FALSE.equals(hasKnownAllergies) && listPresent ? AllergyText.NONE_KNOWN : null;
    }

    private void readSection(Element section) {
        unreadable |= hasText(section);
        for (Element child : childElements(section)) {
            switch (child.getTagName()) {
                case "HasKnownAllergies" -> readFlag(child);
                case "AllergyList" -> readList(child);
                default -> unreadable = true;
            }
        }
    }

    private void readFlag(Element flag) {
        String text = flag.getTextContent().trim();
        if ("true".equalsIgnoreCase(text)) {
            hasKnownAllergies = true;
        } else if ("false".equalsIgnoreCase(text)) {
            // a "true" stated elsewhere wins
            hasKnownAllergies = Boolean.TRUE.equals(hasKnownAllergies);
        } else {
            unreadable = true;
        }
    }

    private void readList(Element list) {
        listPresent = true;
        unreadable |= hasText(list);
        for (Element child : childElements(list)) {
            if ("Allergy".equals(child.getTagName())) {
                readEntry(child);
            } else {
                unreadable = true;
            }
        }
    }

    private void readEntry(Element allergy) {
        if (childElements(allergy).isEmpty()) {
            addEntry(allergy.getTextContent().trim(), "");
            return;
        }
        unreadable |= hasText(allergy);
        addEntry(textOf(allergy, "AllergenName"), textOf(allergy, "Reaction"));
    }

    private void addEntry(String name, String reaction) {
        if (name.isEmpty()) {
            unreadable = true;
        } else {
            entries.add(reaction.isEmpty() ? name : name + " (" + reaction + ")");
        }
    }

    private static String textOf(Element parent, String tag) {
        return childElements(parent).stream()
                .filter(child -> tag.equals(child.getTagName()))
                .map(child -> child.getTextContent().trim())
                .findFirst()
                .orElse("");
    }

    // Text written directly inside an element, not inside one of its child elements. Comments do not count.
    private static boolean hasText(Element element) {
        for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
            boolean text = node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE;
            if (text && !node.getNodeValue().isBlank()) {
                return true;
            }
        }
        return false;
    }

    private static List<Element> childElements(Element parent) {
        List<Element> children = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element) {
                children.add(element);
            }
        }
        return children;
    }
}
