package pl.matsuo.elm.codegen.ts;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import pl.matsuo.elm.codegen.ts.TsAst.Decl;
import pl.matsuo.elm.codegen.ts.TsAst.Expr;
import pl.matsuo.elm.codegen.ts.TsAst.Import;
import pl.matsuo.elm.codegen.ts.TsAst.JsxAttr;
import pl.matsuo.elm.codegen.ts.TsAst.Param;
import pl.matsuo.elm.codegen.ts.TsAst.Stmt;

/**
 * Renders a {@link TsAst.File} as TypeScript or JavaScript source.
 *
 * <p>{@code --lang js} is <em>this class</em> and nothing else: the compiler always builds a fully
 * typed tree, and the JS printer erases it — annotations, type aliases, type-only imports, type
 * arguments and {@code as} casts all drop out. There is no second code path to keep in step.
 *
 * <p>Parenthesisation is driven by a precedence table rather than by defensive wrapping, so the
 * output reads like source someone wrote: {@code a + b * c}, not {@code (a) + ((b) * (c))}.
 */
public final class TsPrinter {

  /** Which language the printer emits. */
  public enum Lang {
    TS,
    JS;

    /** The file extension for a module, given whether it contains JSX. */
    public String extension(boolean jsx) {
      return this == TS ? (jsx ? ".tsx" : ".ts") : (jsx ? ".jsx" : ".js");
    }
  }

  private static final int PREC_PRIMARY = 18;
  private static final int PREC_POSTFIX = 17;
  private static final int PREC_UNARY = 14;
  private static final int PREC_CAST = 9;
  private static final int PREC_TERNARY = 3;
  private static final int PREC_ARROW = 2;

  /** Target line width for wrapping call arguments, array items and object entries. */
  private static final int MAX_WIDTH = 100;

  private static final Map<String, Integer> BIN_PREC =
      Map.ofEntries(
          Map.entry("||", 3),
          Map.entry("??", 3),
          Map.entry("&&", 4),
          Map.entry("|", 5),
          Map.entry("^", 6),
          Map.entry("&", 7),
          Map.entry("==", 8),
          Map.entry("!=", 8),
          Map.entry("===", 8),
          Map.entry("!==", 8),
          Map.entry("<", 9),
          Map.entry(">", 9),
          Map.entry("<=", 9),
          Map.entry(">=", 9),
          Map.entry("instanceof", 9),
          Map.entry("in", 9),
          Map.entry("<<", 10),
          Map.entry(">>", 10),
          Map.entry(">>>", 10),
          Map.entry("+", 11),
          Map.entry("-", 11),
          Map.entry("*", 12),
          Map.entry("/", 12),
          Map.entry("%", 12),
          Map.entry("**", 13));

  private final Lang lang;
  private final StringBuilder out = new StringBuilder();
  private int indent;

  /** Set when the next {@link #pad()} must be suppressed, so an else-if chain stays on one line. */
  private boolean skipPad;

  private TsPrinter(Lang lang) {
    this.lang = lang;
  }

  /** Renders a whole file. */
  public static String print(TsAst.File file, Lang lang) {
    TsPrinter p = new TsPrinter(lang);
    p.file(file);
    return p.out.toString();
  }

  /** Renders a single expression — used by tests and by the Angular template compiler. */
  public static String printExpr(Expr e, Lang lang) {
    TsPrinter p = new TsPrinter(lang);
    p.expr(e, 0);
    return p.out.toString();
  }

  /** Renders a list of statements at top level — used by the scaffold writers. */
  public static String printStmts(List<Stmt> stmts, Lang lang) {
    TsPrinter p = new TsPrinter(lang);
    stmts.forEach(p::stmt);
    return p.out.toString();
  }

  // ------------------------------------------------------------------- file

  private void file(TsAst.File f) {
    boolean wroteImport = false;
    for (Import imp : f.imports()) {
      if (lang == Lang.JS && imp.typeOnly()) {
        continue; // a type-only import has no JS meaning
      }
      importLine(imp);
      wroteImport = true;
    }
    if (wroteImport) {
      out.append('\n');
    }
    boolean first = true;
    for (Decl d : f.decls()) {
      if (lang == Lang.JS && d instanceof Decl.TypeAlias) {
        continue;
      }
      if (!first && !(d instanceof Decl.Comment)) {
        out.append('\n');
      }
      first = false;
      decl(d);
    }
  }

  private void importLine(Import imp) {
    String kw = imp.typeOnly() ? "import type " : "import ";
    if (imp.namespace() != null) {
      out.append(kw).append("* as ").append(imp.namespace());
    } else if (imp.defaultName() != null) {
      out.append(kw).append(imp.defaultName());
    } else if (imp.named().isEmpty()) {
      out.append(kw).append('"').append(imp.from()).append("\";\n");
      return;
    } else {
      out.append(kw).append("{ ").append(String.join(", ", imp.named())).append(" }");
    }
    out.append(" from \"").append(imp.from()).append("\";\n");
  }

  // ----------------------------------------------------------- declarations

  private void decl(Decl d) {
    switch (d) {
      case Decl.Comment c -> {
        for (String line : c.text().split("\n", -1)) {
          line(("// " + line).stripTrailing());
        }
      }
      case Decl.TypeAlias a -> {
        String params = a.params().isEmpty() ? "" : "<" + String.join(", ", a.params()) + ">";
        line((a.exported() ? "export " : "") + "type " + a.name() + params + " = " + TsType.show(a.body()) + ";");
      }
      case Decl.Const c -> {
        pad();
        out.append(c.exported() ? "export " : "").append("const ").append(c.name());
        annotate(c.type());
        out.append(" = ");
        expr(c.init(), 0);
        out.append(";\n");
      }
      case Decl.Fn f -> {
        pad();
        out.append(f.exported() ? "export " : "").append("function ").append(f.name());
        typeParams(f.typeParams());
        out.append('(');
        params(f.params());
        out.append(')');
        annotate(f.ret());
        out.append(" {\n");
        block(f.body());
        line("}");
      }
      case Decl.Raw r -> {
        for (String l : r.text().split("\n", -1)) {
          line(l);
        }
      }
    }
  }

  private void typeParams(List<String> names) {
    if (lang == Lang.TS && !names.isEmpty()) {
      out.append('<').append(String.join(", ", names)).append('>');
    }
  }

  private void params(List<Param> ps) {
    for (int i = 0; i < ps.size(); i++) {
      if (i > 0) {
        out.append(", ");
      }
      out.append(ps.get(i).name());
      annotate(ps.get(i).type());
    }
  }

  /** Appends {@code : T} when emitting TypeScript and a type is present. */
  private void annotate(TsType t) {
    if (lang == Lang.TS && t != null) {
      out.append(": ").append(TsType.show(t));
    }
  }

  // ------------------------------------------------------------- statements

  private void block(List<Stmt> stmts) {
    indent++;
    stmts.forEach(this::stmt);
    indent--;
  }

  private void stmt(Stmt s) {
    switch (s) {
      case Stmt.Const c -> {
        pad();
        out.append("const ").append(c.name());
        annotate(c.type());
        out.append(" = ");
        expr(c.init(), 0);
        out.append(";\n");
      }
      case Stmt.Let l -> {
        pad();
        out.append("let ").append(l.name());
        annotate(l.type());
        if (l.init() != null) {
          out.append(" = ");
          expr(l.init(), 0);
        }
        out.append(";\n");
      }
      case Stmt.Destructure d -> {
        pad();
        out.append("const ").append(d.pattern()).append(" = ");
        expr(d.init(), 0);
        out.append(";\n");
      }
      case Stmt.Return r -> {
        pad();
        out.append("return ");
        expr(r.value(), 0);
        out.append(";\n");
      }
      case Stmt.Throw t -> {
        pad();
        out.append("throw ");
        expr(t.value(), 0);
        out.append(";\n");
      }
      case Stmt.While w -> {
        pad();
        out.append("while (");
        expr(w.cond(), 0);
        out.append(") {\n");
        block(w.body());
        line("}");
      }
      case Stmt.ExprStmt e -> {
        pad();
        // A statement starting with `{` or `(` would parse as a block or be ambiguous.
        boolean wrap = startsWithBrace(e.expr());
        if (wrap) {
          out.append('(');
        }
        expr(e.expr(), 0);
        if (wrap) {
          out.append(')');
        }
        out.append(";\n");
      }
      case Stmt.If i -> {
        pad();
        out.append("if (");
        expr(i.cond(), 0);
        out.append(") {\n");
        block(i.then());
        if (i.els().isEmpty()) {
          line("}");
        } else if (i.els().size() == 1 && i.els().get(0) instanceof Stmt.If nested) {
          pad();
          out.append("} else ");
          skipPad = true; // so `} else if (…)` stays on one line
          stmt(nested);
        } else {
          line("} else {");
          block(i.els());
          line("}");
        }
      }
      case Stmt.Switch sw -> {
        pad();
        out.append("switch (");
        expr(sw.subject(), 0);
        out.append(") {\n");
        indent++;
        for (Stmt.Switch.Case c : sw.cases()) {
          if (c.label() == null) {
            line("default: {");
          } else {
            pad();
            out.append("case ");
            expr(c.label(), 0);
            out.append(": {\n");
          }
          block(c.body());
          line("}");
        }
        indent--;
        line("}");
      }
      case Stmt.Raw r -> {
        for (String l : r.text().split("\n", -1)) {
          line(l);
        }
      }
    }
  }

  // ------------------------------------------------------------ expressions

  /** Prints {@code e}, parenthesising it when its precedence is below {@code min}. */
  private void expr(Expr e, int min) {
    int p = prec(e);
    boolean paren = p < min;
    if (paren) {
      out.append('(');
    }
    emit(e);
    if (paren) {
      out.append(')');
    }
  }

  private void emit(Expr e) {
    switch (e) {
      case Expr.Num n -> out.append(n.integral() ? String.valueOf((long) n.value()) : num(n.value()));
      case Expr.Str s -> out.append(quote(s.value()));
      case Expr.Bool b -> out.append(b.value() ? "true" : "false");
      case Expr.Null ignored -> out.append("null");
      case Expr.Undefined ignored -> out.append("undefined");
      case Expr.Ident i -> out.append(i.name());
      case Expr.Raw r -> out.append(r.text());
      case Expr.Member m -> {
        expr(m.obj(), PREC_POSTFIX);
        out.append('.').append(m.name());
      }
      case Expr.Index ix -> {
        expr(ix.obj(), PREC_POSTFIX);
        out.append('[');
        expr(ix.index(), 0);
        out.append(']');
      }
      case Expr.Call c -> {
        expr(c.fn(), PREC_POSTFIX);
        if (lang == Lang.TS && !c.typeArgs().isEmpty()) {
          out.append('<');
          for (int i = 0; i < c.typeArgs().size(); i++) {
            out.append(i > 0 ? ", " : "").append(TsType.show(c.typeArgs().get(i)));
          }
          out.append('>');
        }
        items('(', c.args(), ')');
      }
      case Expr.Spread s -> {
        out.append("...");
        expr(s.value(), PREC_ARROW);
      }
      case Expr.Arrow a -> {
        arrowHead(a.params(), a.ret());
        // `x => ({a: 1})` — a body that starts with `{` would parse as a block, so parenthesise it.
        // Looking through a cast matters: `{…} as T` starts with a brace just as much.
        if (startsWithBrace(a.body())) {
          out.append('(');
          emit(a.body());
          out.append(')');
        } else {
          expr(a.body(), PREC_ARROW);
        }
      }
      case Expr.ArrowBlock a -> {
        arrowHead(a.params(), a.ret());
        out.append("{\n");
        block(a.body());
        pad();
        out.append('}');
      }
      case Expr.Iife i -> {
        out.append("(()");
        if (lang == Lang.TS && i.ret() != null) {
          out.append(": ").append(TsType.show(i.ret()));
        }
        out.append(" => {\n");
        block(i.body());
        pad();
        out.append("})()");
      }
      case Expr.Obj o -> obj(o);
      case Expr.Arr a -> items('[', a.items(), ']');
      case Expr.Ternary t -> {
        expr(t.cond(), PREC_TERNARY + 1);
        out.append(" ? ");
        expr(t.then(), PREC_ARROW);
        out.append(" : ");
        expr(t.els(), PREC_ARROW);
      }
      case Expr.Bin b -> {
        int p = BIN_PREC.getOrDefault(b.op(), 8);
        boolean rightAssoc = b.op().equals("**");
        expr(b.left(), rightAssoc ? p + 1 : p);
        out.append(' ').append(b.op()).append(' ');
        expr(b.right(), rightAssoc ? p : p + 1);
      }
      case Expr.Un u -> {
        out.append(u.op());
        if (Character.isLetter(u.op().charAt(0))) {
          out.append(' ');
        }
        expr(u.operand(), PREC_UNARY);
      }
      case Expr.Cast c -> {
        if (lang == Lang.JS) {
          emit(c.expr());
        } else {
          expr(c.expr(), PREC_CAST + 1);
          out.append(" as ").append(TsType.show(c.type()));
        }
      }
      case Expr.Tpl t -> {
        out.append('`');
        for (int i = 0; i < t.quasis().size(); i++) {
          out.append(t.quasis().get(i).replace("\\", "\\\\").replace("`", "\\`").replace("${", "\\${"));
          if (i < t.exprs().size()) {
            out.append("${");
            expr(t.exprs().get(i), 0);
            out.append('}');
          }
        }
        out.append('`');
      }
      case Expr.Jsx j -> jsx(j.tag(), j.attrs(), j.children());
      case Expr.JsxFragment f -> jsx(null, List.of(), f.children());
      case Expr.JsxText t -> out.append(escapeJsxText(t.text()));
    }
  }

  private void arrowHead(List<Param> ps, TsType ret) {
    out.append('(');
    params(ps);
    out.append(')');
    if (lang == Lang.TS && ret != null) {
      out.append(": ").append(TsType.show(ret));
    }
    out.append(" => ");
  }

  private void obj(Expr.Obj o) {
    if (o.entries().isEmpty()) {
      out.append("{}");
      return;
    }
    int budget = MAX_WIDTH - column() - 4;
    boolean oneLine = budget >= 0;
    if (oneLine) {
      int rem = budget;
      for (int i = 0; i < o.entries().size(); i++) {
        if (i > 0) rem -= 2;
        Expr.Obj.Entry entry = o.entries().get(i);
        rem =
            switch (entry) {
              case Expr.Obj.Entry.Prop p ->
                  estimateInline(p.value(), rem - TsType.propKey(p.key()).length() - 2);
              case Expr.Obj.Entry.Spread s -> estimateInline(s.value(), rem - 3);
            };
        if (rem < 0) {
          oneLine = false;
          break;
        }
      }
    }
    if (oneLine) {
      out.append("{ ");
      for (int i = 0; i < o.entries().size(); i++) {
        if (i > 0) out.append(", ");
        switch (o.entries().get(i)) {
          case Expr.Obj.Entry.Prop p -> {
            out.append(TsType.propKey(p.key())).append(": ");
            expr(p.value(), PREC_ARROW);
          }
          case Expr.Obj.Entry.Spread s -> {
            out.append("...");
            expr(s.value(), PREC_ARROW);
          }
        }
      }
      out.append(" }");
      return;
    }
    out.append("{\n");
    indent++;
    for (int i = 0; i < o.entries().size(); i++) {
      pad();
      switch (o.entries().get(i)) {
        case Expr.Obj.Entry.Prop p -> {
          out.append(TsType.propKey(p.key())).append(": ");
          expr(p.value(), PREC_ARROW);
        }
        case Expr.Obj.Entry.Spread s -> {
          out.append("...");
          expr(s.value(), PREC_ARROW);
        }
      }
      out.append(i < o.entries().size() - 1 ? ",\n" : "\n");
    }
    indent--;
    pad();
    out.append('}');
  }

  /**
   * Prints a comma-separated list between {@code open} and {@code close}, on one line when it fits
   * and one item per line when it does not. Uses bounded O(1)-depth inline width estimation so
   * deeply nested views print in O(N) into the single {@code StringBuilder} instead of O(N×D).
   */
  private void items(char open, List<Expr> exprs, char close) {
    out.append(open);
    if (exprs.isEmpty()) {
      out.append(close);
      return;
    }
    int budget = MAX_WIDTH - column() - 2;
    boolean oneLine = budget >= 0;
    if (oneLine) {
      int rem = budget;
      for (int i = 0; i < exprs.size(); i++) {
        if (i > 0) rem -= 2;
        rem = estimateInline(exprs.get(i), rem);
        if (rem < 0) {
          oneLine = false;
          break;
        }
      }
    }
    if (oneLine) {
      for (int i = 0; i < exprs.size(); i++) {
        if (i > 0) out.append(", ");
        expr(exprs.get(i), PREC_ARROW);
      }
      out.append(close);
      return;
    }
    out.append('\n');
    indent++;
    for (int i = 0; i < exprs.size(); i++) {
      pad();
      expr(exprs.get(i), PREC_ARROW);
      out.append(i < exprs.size() - 1 ? ",\n" : "\n");
    }
    indent--;
    pad();
    out.append(close);
  }

  /**
   * Estimates remaining line budget after printing {@code e} inline, returning {@code -1} as soon
   * as {@code budget} is exceeded or a multi-line construct is encountered. Strictly bounded by
   * {@code budget} (~100 chars), so printing is linear overall.
   */
  private int estimateInline(Expr e, int budget) {
    if (budget < 0) return -1;
    return switch (e) {
      case Expr.Num n -> budget - num(n.value()).length();
      case Expr.Str s -> budget - s.value().length() - 2;
      case Expr.Bool b -> budget - (b.value() ? 4 : 5);
      case Expr.Null ignored -> budget - 4;
      case Expr.Undefined ignored -> budget - 9;
      case Expr.Ident id -> budget - id.name().length();
      case Expr.Member m -> estimateInline(m.obj(), budget - m.name().length() - 1);
      case Expr.Index ix -> estimateInline(ix.index(), estimateInline(ix.obj(), budget - 2));
      case Expr.Un u -> estimateInline(u.operand(), budget - u.op().length() - 1);
      case Expr.Spread s -> estimateInline(s.value(), budget - 3);
      case Expr.Bin b -> estimateInline(b.right(), estimateInline(b.left(), budget - b.op().length() - 2));
      case Expr.Ternary t ->
          estimateInline(t.els(), estimateInline(t.then(), estimateInline(t.cond(), budget - 6)));
      case Expr.Cast c ->
          lang == Lang.JS
              ? estimateInline(c.expr(), budget)
              : estimateInline(c.expr(), budget - 4 - TsType.show(c.type()).length());
      case Expr.Call c -> {
        int rem = estimateInline(c.fn(), budget - 2);
        if (lang == Lang.TS && !c.typeArgs().isEmpty()) {
          rem -= 2;
          for (TsType t : c.typeArgs()) rem -= TsType.show(t).length() + 2;
        }
        for (int i = 0; i < c.args().size() && rem >= 0; i++) {
          if (i > 0) rem -= 2;
          rem = estimateInline(c.args().get(i), rem);
        }
        yield rem;
      }
      case Expr.Arr a -> {
        int rem = budget - 2;
        for (int i = 0; i < a.items().size() && rem >= 0; i++) {
          if (i > 0) rem -= 2;
          rem = estimateInline(a.items().get(i), rem);
        }
        yield rem;
      }
      case Expr.Obj o -> {
        if (o.entries().isEmpty()) yield budget - 2;
        int rem = budget - 4;
        for (int i = 0; i < o.entries().size() && rem >= 0; i++) {
          if (i > 0) rem -= 2;
          rem =
              switch (o.entries().get(i)) {
                case Expr.Obj.Entry.Prop p ->
                    estimateInline(p.value(), rem - TsType.propKey(p.key()).length() - 2);
                case Expr.Obj.Entry.Spread s -> estimateInline(s.value(), rem - 3);
              };
        }
        yield rem;
      }
      case Expr.Arrow a -> {
        int rem = budget - 6 - a.params().size() * 4;
        yield estimateInline(a.body(), rem);
      }
      case Expr.Tpl t -> {
        int rem = budget - 2;
        for (String q : t.quasis()) rem -= q.length();
        for (Expr ex : t.exprs()) rem = estimateInline(ex, rem - 3);
        yield rem;
      }
      case Expr.Raw r -> r.text().indexOf('\n') >= 0 ? -1 : budget - r.text().length();
      case Expr.Iife _, Expr.ArrowBlock _, Expr.Jsx _, Expr.JsxFragment _,
          Expr.JsxText _ -> -1;
    };
  }

  /** How far into the current line the output has got. */
  private int column() {
    int nl = out.lastIndexOf("\n");
    return out.length() - nl - 1;
  }

  // -------------------------------------------------------------------- JSX

  /** Prints a JSX element, or a fragment when {@code tag} is null. */
  private void jsx(String tag, List<JsxAttr> attrs, List<Expr> children) {
    String open = tag == null ? "" : tag;
    out.append('<').append(open);
    for (JsxAttr a : attrs) {
      out.append(' ');
      switch (a) {
        case JsxAttr.Named n -> {
          out.append(n.name());
          if (n.value() instanceof Expr.Str s) {
            out.append('=').append(quote(s.value()));
          } else if (n.value() instanceof Expr.Bool b && b.value()) {
            // `disabled` rather than `disabled={true}`
          } else {
            out.append("={");
            expr(n.value(), 0);
            out.append('}');
          }
        }
        case JsxAttr.Spread s -> {
          out.append("{...");
          expr(s.value(), 0);
          out.append('}');
        }
      }
    }
    if (children.isEmpty() && tag != null) {
      out.append(" />");
      return;
    }
    out.append('>');
    boolean inline = children.size() == 1 && children.get(0) instanceof Expr.JsxText;
    if (inline) {
      emit(children.get(0));
    } else {
      out.append('\n');
      indent++;
      for (Expr c : children) {
        pad();
        jsxChild(c);
        out.append('\n');
      }
      indent--;
      pad();
    }
    out.append("</").append(open).append('>');
  }

  /** A JSX child is written bare when it is itself JSX or literal text, and braced otherwise. */
  private void jsxChild(Expr c) {
    if (c instanceof Expr.Jsx || c instanceof Expr.JsxFragment || c instanceof Expr.JsxText) {
      emit(c);
    } else {
      out.append('{');
      expr(c, 0);
      out.append('}');
    }
  }

  private static String escapeJsxText(String s) {
    return s.replace("{", "&#123;").replace("}", "&#125;").replace("<", "&lt;").replace(">", "&gt;");
  }

  // ------------------------------------------------------------- primitives

  private static int prec(Expr e) {
    return switch (e) {
      case Expr.Bin b -> BIN_PREC.getOrDefault(b.op(), 8);
      case Expr.Un ignored -> PREC_UNARY;
      case Expr.Cast ignored -> PREC_CAST;
      case Expr.Ternary ignored -> PREC_TERNARY;
      case Expr.Arrow ignored -> PREC_ARROW;
      case Expr.ArrowBlock ignored -> PREC_ARROW;
      case Expr.Spread ignored -> PREC_ARROW;
      case Expr.Member ignored -> PREC_POSTFIX;
      case Expr.Index ignored -> PREC_POSTFIX;
      case Expr.Call ignored -> PREC_POSTFIX;
      default -> PREC_PRIMARY;
    };
  }

  /** Whether this expression's rendering starts with {@code &#123;}, through any casts. */
  private static boolean startsWithBrace(Expr e) {
    return switch (e) {
      case Expr.Obj ignored -> true;
      case Expr.Cast c -> startsWithBrace(c.expr());
      default -> false;
    };
  }

  /** A JS number literal that round-trips: integral doubles print without a trailing {@code .0}. */
  private static String num(double d) {
    if (d == Math.rint(d) && !Double.isInfinite(d) && Math.abs(d) < 1e21) {
      return String.valueOf((long) d);
    }
    return String.valueOf(d);
  }

  /** A double-quoted string literal with the control characters and quotes escaped. */
  static String quote(String s) {
    StringBuilder sb = new StringBuilder("\"");
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '\\' -> sb.append("\\\\");
        case '"' -> sb.append("\\\"");
        case '\n' -> sb.append("\\n");
        case '\r' -> sb.append("\\r");
        case '\t' -> sb.append("\\t");
        default -> {
          if (c < 0x20) {
            sb.append(String.format("\\u%04x", (int) c));
          } else {
            sb.append(c);
          }
        }
      }
    }
    return sb.append('"').toString();
  }

  private static final String[] INDENTS = new String[32];

  static {
    for (int i = 0; i < INDENTS.length; i++) {
      INDENTS[i] = "  ".repeat(i);
    }
  }

  private void pad() {
    if (skipPad) {
      skipPad = false;
      return;
    }
    out.append(indent < INDENTS.length ? INDENTS[indent] : "  ".repeat(indent));
  }

  private void line(String text) {
    pad();
    out.append(text).append('\n');
  }
}
