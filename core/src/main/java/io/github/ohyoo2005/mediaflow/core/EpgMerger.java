package io.github.ohyoo2005.mediaflow.core;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.StringWriter;
import java.util.HashMap;
import java.util.List;
import java.util.zip.GZIPInputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/** Merges XMLTV guides, keeping only catalog channels. External entities are disabled. */
public final class EpgMerger {

    private static final int MAX_UNPACKED = 64 * 1024 * 1024;

    private EpgMerger() {}

    /** @param xml null when nothing usable was found */
    public record Merged(String xml, int brokenDocuments) {}

    public static Merged merge(List<byte[]> documents, ChannelCatalog catalog, java.time.Duration shift)
            throws Exception {
        return new Merged(merge(documents, catalog), 0);
    }

    public static String merge(List<byte[]> documents, ChannelCatalog catalog) throws Exception {
        var channels = new StringBuilder();
        var programmes = new StringBuilder();
        var done = new java.util.HashSet<String>();
        for (byte[] document : documents) {
            byte[] xml = unpack(document);
            var factory = XMLInputFactory.newFactory();
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
            var reader = factory.createXMLStreamReader(new ByteArrayInputStream(xml));
            var ids = new HashMap<String, ChannelCatalog.Channel>();
            while (reader.hasNext()) {
                if (reader.next() != XMLStreamConstants.START_ELEMENT) continue;
                if (reader.getLocalName().equals("channel")) {
                    String id = reader.getAttributeValue(null, "id");
                    String name = firstText(reader, "display-name");
                    var channel = name == null ? null : catalog.match(name).orElse(null);
                    if (channel != null && done.add(channel.id())) {
                        ids.put(id, channel);
                        channels.append("<channel id=\"").append(escape(channel.name())).append("\"><display-name>")
                                .append(escape(channel.name())).append("</display-name></channel>\n");
                    }
                } else if (reader.getLocalName().equals("programme")) {
                    var channel = ids.get(reader.getAttributeValue(null, "channel"));
                    if (channel == null) continue;
                    String start = reader.getAttributeValue(null, "start");
                    String stop = reader.getAttributeValue(null, "stop");
                    String title = firstText(reader, "title");
                    if (start == null || title == null) continue;
                    programmes.append("<programme channel=\"").append(escape(channel.name()))
                            .append("\" start=\"").append(escape(start)).append('"');
                    if (stop != null) programmes.append(" stop=\"").append(escape(stop)).append('"');
                    programmes.append("><title>").append(escape(title)).append("</title></programme>\n");
                }
            }
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<tv>\n" + channels + programmes + "</tv>\n";
    }

    private static byte[] unpack(byte[] data) throws java.io.IOException {
        if (data.length < 2 || (data[0] & 0xff) != 0x1f || (data[1] & 0xff) != 0x8b) return data;
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(data))) {
            byte[] out = in.readNBytes(MAX_UNPACKED + 1);
            if (out.length > MAX_UNPACKED) throw new java.io.IOException("guide too large");
            return out;
        }
    }

    private static String firstText(XMLStreamReader reader, String child) throws XMLStreamException {
        String parent = reader.getLocalName();
        String found = null;
        while (reader.hasNext()) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT && reader.getLocalName().equals(child) && found == null) {
                found = reader.getElementText();
            } else if (event == XMLStreamConstants.END_ELEMENT && reader.getLocalName().equals(parent)) {
                break;
            }
        }
        return found;
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
