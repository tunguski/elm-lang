package pl.matsuo.elm.html;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import pl.matsuo.elm.error.ElmRuntimeError;
import pl.matsuo.elm.runtime.ElmData;
import pl.matsuo.elm.runtime.ElmList;

/** Renders a virtual-DOM value (see {@link VDom}) to an HTML/SVG string. Event handlers are
 * ignored; attributes and inline styles are emitted deterministically. */
public final class HtmlRender {

  private static final Set<String> VOID =
      Set.of("br", "hr", "img", "input", "meta", "link", "area", "base", "col", "source");

  private HtmlRender() {}

  public static String render(Object node) {
    StringBuilder sb = new StringBuilder();
    renderInto(sb, node);
    return sb.toString();
  }

  private static void renderInto(StringBuilder sb, Object node) {
    if (!(node instanceof ElmData d)) {
      throw new ElmRuntimeError("Not an Html value: " + node);
    }
    switch (d.ctor()) {
      case VDom.TEXT -> appendEscapedText(sb, (String) d.arg(0));
      case VDom.NODE -> renderElement(sb, d);
      default -> throw new ElmRuntimeError("Not an Html node: " + d.ctor());
    }
  }

  private static void renderElement(StringBuilder sb, ElmData node) {
    String tag = (String) node.arg(0);
    sb.append('<').append(tag);

    Map<String, String> attrs = null;
    Map<String, String> styles = null;
    for (ElmList cur = (ElmList) node.arg(1); cur instanceof ElmList.Cons c; cur = c.tail()) {
      ElmData attr = (ElmData) c.head();
      switch (attr.ctor()) {
        case VDom.ATT, VDom.PROP -> {
          String name = (String) attr.arg(0);
          Object value = attr.arg(1);
          if (value instanceof Boolean b) {
            if (b) {
              if (attrs == null) attrs = new LinkedHashMap<>();
              attrs.put(name, name);
            }
          } else {
            if (attrs == null) attrs = new LinkedHashMap<>();
            attrs.put(name, String.valueOf(value));
          }
        }
        case VDom.STYLE -> {
          if (styles == null) styles = new LinkedHashMap<>();
          styles.put((String) attr.arg(0), String.valueOf(attr.arg(1)));
        }
        case VDom.ON -> {
          // events are not part of static rendering
        }
        default -> throw new ElmRuntimeError("Unknown attribute: " + attr.ctor());
      }
    }
    if (attrs != null) {
      for (Map.Entry<String, String> e : attrs.entrySet()) {
        sb.append(' ').append(e.getKey()).append("=\"");
        appendEscapedAttr(sb, e.getValue());
        sb.append('"');
      }
    }
    if (styles != null) {
      sb.append(" style=\"");
      for (Map.Entry<String, String> e : styles.entrySet()) {
        appendEscapedAttr(sb, e.getKey());
        sb.append(':');
        appendEscapedAttr(sb, e.getValue());
        sb.append(';');
      }
      sb.append('"');
    }

    if (VOID.contains(tag)) {
      sb.append('>');
      return;
    }
    sb.append('>');
    for (ElmList cur = (ElmList) node.arg(2); cur instanceof ElmList.Cons c; cur = c.tail()) {
      renderInto(sb, c.head());
    }
    sb.append("</").append(tag).append('>');
  }

  private static void appendEscapedText(StringBuilder sb, String s) {
    for (int i = 0, len = s.length(); i < len; i++) {
      char c = s.charAt(i);
      switch (c) {
        case '&' -> sb.append("&amp;");
        case '<' -> sb.append("&lt;");
        case '>' -> sb.append("&gt;");
        default -> sb.append(c);
      }
    }
  }

  private static void appendEscapedAttr(StringBuilder sb, String s) {
    for (int i = 0, len = s.length(); i < len; i++) {
      char c = s.charAt(i);
      switch (c) {
        case '&' -> sb.append("&amp;");
        case '"' -> sb.append("&quot;");
        default -> sb.append(c);
      }
    }
  }
}
