package io.github.ohyoo2005.mediaflow.core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/** Merges XMLTV guides, keeping only catalog channels. External entities are disabled. */
public final class EpgMerger {

    private static final int MAX_UNPACKED = 64 * 1024 * 1024;

    private EpgMerger() {}

    /** @param xml null when nothing usable was found */
    public record Merged(String xml, int brokenDocuments) {}

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final Pattern XMLTV_TIME = Pattern.compile("(\\d{14})(.*)");

    public static String merge(List<byte[]> documents, ChannelCatalog catalog) throws Exception {
        var merged = merge(documents, catalog, Duration.ZERO);
        return merged.xml() != null ? merged.xml() : "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<tv>\n</tv>\n";
    }

    /** Documents are read one by one; a damaged one contributes nothing and costs nothing else. */
    public static Merged merge(List<byte[]> documents, ChannelCatalog catalog, Duration shift) {
        var guide = new LinkedHashMap<ChannelCatalog.Channel, String>();
        int broken = 0;
        for (byte[] document : documents) {
            try {
                // the first document that has programmes for a channel provides it
                read(unpack(document), catalog, shift).forEach(guide::putIfAbsent);
            } catch (IOException | XMLStreamException e) {
                broken++;
            }
        }
        if (guide.isEmpty()) return new Merged(null, broken);
        var channels = new StringBuilder();
        guide.keySet().forEach(channel -> channels.append("<channel id=\"").append(escape(channel.name()))
                .append("\"><display-name>").append(escape(channel.name())).append("</display-name></channel>\n"));
        return new Merged("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<tv>\n" + channels
                + String.join("", guide.values()) + "</tv>\n", broken);
    }

    /** @return programme elements by catalog channel */
    private static Map<ChannelCatalog.Channel, String> read(byte[] xml, ChannelCatalog catalog, Duration shift)
            throws XMLStreamException {
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        var reader = factory.createXMLStreamReader(new ByteArrayInputStream(xml));
        var ids = new HashMap<String, ChannelCatalog.Channel>();
        var programmes = new LinkedHashMap<ChannelCatalog.Channel, StringBuilder>();
        var claimed = new HashMap<ChannelCatalog.Channel, String>(); // one id per channel within a document
        while (reader.hasNext()) {
            if (reader.next() != XMLStreamConstants.START_ELEMENT) continue;
            if (reader.getLocalName().equals("channel")) {
                String id = reader.getAttributeValue(null, "id");
                var channel = texts(reader, "display-name").stream()
                        .flatMap(name -> catalog.match(name).stream())
                        .findFirst()
                        .or(() -> id == null ? Optional.empty() : catalog.match(id));
                channel.ifPresent(c -> ids.put(id, c));
            } else if (reader.getLocalName().equals("programme")) {
                String id = reader.getAttributeValue(null, "channel");
                var channel = ids.get(id);
                if (channel == null || !claimed.computeIfAbsent(channel, k -> id).equals(id)) continue;
                String start = reader.getAttributeValue(null, "start");
                String stop = reader.getAttributeValue(null, "stop");
                var titles = texts(reader, "title");
                if (start == null || titles.isEmpty()) continue;
                var out = programmes.computeIfAbsent(channel, k -> new StringBuilder());
                out.append("<programme channel=\"").append(escape(channel.name()))
                        .append("\" start=\"").append(escape(shifted(start, shift))).append('"');
                if (stop != null) out.append(" stop=\"").append(escape(shifted(stop, shift))).append('"');
                out.append("><title>").append(escape(titles.getFirst())).append("</title></programme>\n");
            }
        }
        var result = new LinkedHashMap<ChannelCatalog.Channel, String>();
        programmes.forEach((channel, text) -> result.put(channel, text.toString()));
        return result;
    }

    /** Times that cannot be read are passed through unchanged. */
    private static String shifted(String time, Duration shift) {
        var parts = XMLTV_TIME.matcher(time);
        if (shift.isZero() || !parts.matches()) return time;
        try {
            return LocalDateTime.parse(parts.group(1), TIME).plus(shift).format(TIME) + parts.group(2);
        } catch (DateTimeException e) {
            return time;
        }
    }

    private static byte[] unpack(byte[] data) throws java.io.IOException {
        if (data.length < 2 || (data[0] & 0xff) != 0x1f || (data[1] & 0xff) != 0x8b) return data;
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(data))) {
            byte[] out = in.readNBytes(MAX_UNPACKED + 1);
            if (out.length > MAX_UNPACKED) throw new java.io.IOException("guide too large");
            return out;
        }
    }

    /** The text of every direct {@code child} element; leaves the reader at the parent's end. */
    private static List<String> texts(XMLStreamReader reader, String child) throws XMLStreamException {
        String parent = reader.getLocalName();
        var found = new ArrayList<String>();
        while (reader.hasNext()) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT && reader.getLocalName().equals(child)) {
                found.add(reader.getElementText());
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
