package ferron.pentaho.output;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import org.pentaho.di.core.xml.XMLHandler;
import org.w3c.dom.Node;

/** Store choices by destination name, independently of the optional metadata cache. */
final class LengthSettings {
    static final String TAG = "ferron_length_validation";
    static final LengthSettings OFF = new LengthSettings(false, Collections.<String>emptySet());
    final boolean enabled;
    final Set<String> targets;

    LengthSettings(boolean enabled, Set<String> targets) {
        this.enabled = enabled;
        this.targets = Collections.unmodifiableSet(new LinkedHashSet<>(targets));
    }

    String xml() {
        StringBuilder out = new StringBuilder("<" + TAG + ">");
        out.append(XMLHandler.addTagValue("enabled", enabled));
        for (String target : targets) out.append(XMLHandler.addTagValue("target", target));
        return out.append("</").append(TAG).append(">").toString();
    }

    static LengthSettings read(Node node) {
        if (node == null) return OFF;
        Set<String> names = new LinkedHashSet<>();
        int count = XMLHandler.countNodes(node, "target");
        for (int i = 0; i < count; i++) {
            String name = XMLHandler.getSubNodeByNr(node, "target", i).getTextContent();
            if (name != null && !name.isEmpty()) names.add(name);
        }
        return new LengthSettings("Y".equals(XMLHandler.getTagValue(node, "enabled")), names);
    }

    static LengthSettings repository(String xml) {
        if (xml == null || xml.isEmpty() || xml.contains("<!")) return OFF;
        try { return read(XMLHandler.loadXMLString(xml, TAG)); }
        catch (Exception invalid) { return OFF; }
    }
}
