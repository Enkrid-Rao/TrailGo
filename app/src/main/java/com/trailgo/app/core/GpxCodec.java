package com.trailgo.app.core;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import java.io.IOException;

/**
 * GPX 1.1 导入导出（纯 JAXP 实现，Android 与 JVM 单元测试通用）。
 * GPX 标准坐标系为 WGS84。
 */
public final class GpxCodec {
    private GpxCodec() {
    }

    public static String toGpx(String name, List<CoordPoint> trackWgs) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<gpx version=\"1.1\" creator=\"TrailGo\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n");
        sb.append("  <metadata><name>").append(escapeXml(name)).append("</name></metadata>\n");
        sb.append("  <trk><name>").append(escapeXml(name)).append("</name><trkseg>\n");
        for (CoordPoint p : trackWgs) {
            sb.append(String.format(java.util.Locale.US, "    <trkpt lat=\"%.7f\" lon=\"%.7f\"/>\n", p.lat, p.lng));
        }
        sb.append("  </trkseg></trk>\n</gpx>\n");
        return sb.toString();
    }

    public static byte[] toGpxBytes(String name, List<CoordPoint> trackWgs) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] data = toGpx(name, trackWgs).getBytes(StandardCharsets.UTF_8);
        bos.write(data, 0, data.length);
        return bos.toByteArray();
    }

    /**
     * 解析 GPX 文件，优先提取所有 trkpt（按 track/segment 顺序拼接），
     * 没有 trkpt 时提取 rtept，再没有则提取顶层 wpt。返回 WGS84 坐标列表。
     */
    public static List<CoordPoint> parse(InputStream in) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        // 禁用外部实体，防 XXE
        try {
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        } catch (Exception ignored) {
        }
        Document doc;
        try {
            doc = dbf.newDocumentBuilder().parse(in);
        } catch (SAXException | IOException | ParserConfigurationException e) {
            throw new Exception("GPX 解析失败：" + e.getMessage(), e);
        }
        doc.getDocumentElement().normalize();

        List<CoordPoint> pts = collectByTag(doc, "trkpt");
        if (pts.isEmpty()) {
            pts = collectByTag(doc, "rtept");
        }
        if (pts.isEmpty()) {
            pts = collectByTag(doc, "wpt");
        }
        if (pts.size() < 2) {
            throw new Exception("GPX 中有效轨迹点不足 2 个");
        }
        return pts;
    }

    public static String extractName(InputStream in, String fallback) {
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setNamespaceAware(true);
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document doc = dbf.newDocumentBuilder().parse(in);
            NodeList names = doc.getElementsByTagNameNS("*", "name");
            if (names.getLength() > 0) {
                String t = names.item(0).getTextContent();
                if (t != null && !t.trim().isEmpty()) {
                    return t.trim();
                }
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private static List<CoordPoint> collectByTag(Document doc, String tag) {
        List<CoordPoint> list = new ArrayList<>();
        NodeList nodes = doc.getElementsByTagNameNS("*", tag);
        if (nodes.getLength() == 0) {
            nodes = doc.getElementsByTagName(tag);
        }
        for (int i = 0; i < nodes.getLength(); i++) {
            Node n = nodes.item(i);
            if (n.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            Element el = (Element) n;
            String latStr = el.getAttribute("lat");
            String lonStr = el.getAttribute("lon");
            if (lonStr.isEmpty()) {
                lonStr = el.getAttribute("lng");
            }
            try {
                double lat = Double.parseDouble(latStr.trim());
                double lon = Double.parseDouble(lonStr.trim());
                list.add(new CoordPoint(lat, lon));
            } catch (Exception ignored) {
            }
        }
        return list;
    }

    private static String escapeXml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    public static void write(OutputStream out, String name, List<CoordPoint> trackWgs) throws IOException {
        out.write(toGpxBytes(name, trackWgs));
        out.flush();
    }
}
