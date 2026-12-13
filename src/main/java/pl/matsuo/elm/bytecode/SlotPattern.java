package pl.matsuo.elm.bytecode;

import java.util.List;
import java.util.Map;
import java.util.Set;
import pl.matsuo.elm.ast.Pattern;
import pl.matsuo.elm.runtime.ElmChar;
import pl.matsuo.elm.runtime.ElmData;
import pl.matsuo.elm.runtime.ElmList;
import pl.matsuo.elm.runtime.ElmRecord;
import pl.matsuo.elm.runtime.ElmTuple;

/**
 * Compiled pattern matcher for fast-frame bytecode chunks: writes bound variables directly into
 * flat operand-stack local slots ({@code stack[baseSp + slot]}) instead of allocating a {@code
 * Scope} frame or interpreting the AST {@link Pattern} tree at runtime.
 */
abstract class SlotPattern {

  /** Matches {@code value} and writes any bound variables into {@code stack[baseSp + slot]}. */
  abstract boolean match(Object value, Object[] stack, int baseSp);

  /** Collects every variable name bound by {@code p} into {@code out}. */
  static void collectBoundNames(Pattern p, Set<String> out) {
    switch (p) {
      case Pattern.Var v -> out.add(v.name());
      case Pattern.Alias a -> {
        out.add(a.name());
        collectBoundNames(a.pattern(), out);
      }
      case Pattern.Ctor c -> {
        for (Pattern a : c.args()) {
          collectBoundNames(a, out);
        }
      }
      case Pattern.Tuple t -> {
        for (Pattern it : t.items()) {
          collectBoundNames(it, out);
        }
      }
      case Pattern.ListPat l -> {
        for (Pattern it : l.items()) {
          collectBoundNames(it, out);
        }
      }
      case Pattern.Cons cs -> {
        collectBoundNames(cs.head(), out);
        collectBoundNames(cs.tail(), out);
      }
      case Pattern.RecordPat r -> out.addAll(r.fields());
      default -> {}
    }
  }

  /**
   * Compiles {@code p} into a {@link SlotPattern}, allocating fresh local slot indices in {@code
   * frame} for every bound variable.
   */
  static SlotPattern compile(Pattern p, Map<String, Integer> frame, int[] nextSlot) {
    return switch (p) {
      case Pattern.Wildcard ignored -> WILDCARD;
      case Pattern.Unit ignored -> WILDCARD;
      case Pattern.Var v -> new VarPat(allocSlot(v.name(), frame, nextSlot));
      case Pattern.IntLit i -> new IntPat(i.value());
      case Pattern.StrLit s -> new StrPat(s.value());
      case Pattern.CharLit c -> new CharPat(c.codePoint());
      case Pattern.Alias a -> {
        SlotPattern inner = compile(a.pattern(), frame, nextSlot);
        int slot = allocSlot(a.name(), frame, nextSlot);
        yield new AliasPat(inner, slot);
      }
      case Pattern.Tuple t -> {
        List<Pattern> items = t.items();
        int n = items.size();
        SlotPattern[] compiled = new SlotPattern[n];
        for (int i = 0; i < n; i++) {
          compiled[i] = compile(items.get(i), frame, nextSlot);
        }
        yield n == 2 ? new Tuple2Pat(compiled[0], compiled[1]) : new TupleNPat(compiled);
      }
      case Pattern.Ctor c -> {
        String name = c.name().intern();
        if (name == "True") {
          yield TRUE_PAT;
        }
        if (name == "False") {
          yield FALSE_PAT;
        }
        List<Pattern> args = c.args();
        int n = args.size();
        if (n == 0) {
          yield new Ctor0Pat(name);
        }
        SlotPattern[] compiled = new SlotPattern[n];
        for (int i = 0; i < n; i++) {
          compiled[i] = compile(args.get(i), frame, nextSlot);
        }
        yield switch (n) {
          case 1 -> new Ctor1Pat(name, compiled[0]);
          case 2 -> new Ctor2Pat(name, compiled[0], compiled[1]);
          default -> new CtorNPat(name, compiled);
        };
      }
      case Pattern.ListPat l -> {
        List<Pattern> items = l.items();
        if (items.isEmpty()) {
          yield EMPTY_LIST;
        }
        SlotPattern[] compiled = new SlotPattern[items.size()];
        for (int i = 0; i < compiled.length; i++) {
          compiled[i] = compile(items.get(i), frame, nextSlot);
        }
        yield new ListPat(compiled);
      }
      case Pattern.Cons cs -> {
        SlotPattern head = compile(cs.head(), frame, nextSlot);
        SlotPattern tail = compile(cs.tail(), frame, nextSlot);
        if (head instanceof VarPat hv && tail instanceof VarPat tv) {
          yield new ConsVarVarPat(hv.slot, tv.slot);
        }
        yield new ConsPat(head, tail);
      }
      case Pattern.RecordPat r -> {
        List<String> fs = r.fields();
        int n = fs.size();
        String[] fields = new String[n];
        int[] slots = new int[n];
        for (int i = 0; i < n; i++) {
          String f = fs.get(i).intern();
          fields[i] = f;
          slots[i] = allocSlot(f, frame, nextSlot);
        }
        yield new RecordPat(fields, slots);
      }
    };
  }

  private static int allocSlot(String name, Map<String, Integer> frame, int[] nextSlot) {
    int slot = nextSlot[0]++;
    frame.put(name, slot);
    return slot;
  }

  // --- specialized pattern nodes -----------------------------------------

  private static final SlotPattern WILDCARD =
      new SlotPattern() {
        @Override
        boolean match(Object value, Object[] stack, int baseSp) {
          return true;
        }
      };

  private static final SlotPattern TRUE_PAT =
      new SlotPattern() {
        @Override
        boolean match(Object value, Object[] stack, int baseSp) {
          return Boolean.TRUE.equals(value);
        }
      };

  private static final SlotPattern FALSE_PAT =
      new SlotPattern() {
        @Override
        boolean match(Object value, Object[] stack, int baseSp) {
          return Boolean.FALSE.equals(value);
        }
      };

  private static final SlotPattern EMPTY_LIST =
      new SlotPattern() {
        @Override
        boolean match(Object value, Object[] stack, int baseSp) {
          return value == ElmList.NIL || value instanceof ElmList.Nil;
        }
      };

  static final class VarPat extends SlotPattern {
    final int slot;

    VarPat(int slot) {
      this.slot = slot;
    }

    @Override
    boolean match(Object value, Object[] stack, int baseSp) {
      stack[baseSp + slot] = value;
      return true;
    }
  }

  private static final class IntPat extends SlotPattern {
    private final long expected;

    IntPat(long expected) {
      this.expected = expected;
    }

    @Override
    boolean match(Object value, Object[] stack, int baseSp) {
      return value instanceof Long l && l.longValue() == expected;
    }
  }

  private static final class StrPat extends SlotPattern {
    private final String expected;

    StrPat(String expected) {
      this.expected = expected;
    }

    @Override
    boolean match(Object value, Object[] stack, int baseSp) {
      return expected.equals(value);
    }
  }

  private static final class CharPat extends SlotPattern {
    private final int codePoint;

    CharPat(int codePoint) {
      this.codePoint = codePoint;
    }

    @Override
    boolean match(Object value, Object[] stack, int baseSp) {
      return value instanceof ElmChar ch && ch.codePoint() == codePoint;
    }
  }

  private static final class AliasPat extends SlotPattern {
    private final SlotPattern inner;
    private final int slot;

    AliasPat(SlotPattern inner, int slot) {
      this.inner = inner;
      this.slot = slot;
    }

    @Override
    boolean match(Object value, Object[] stack, int baseSp) {
      if (!inner.match(value, stack, baseSp)) {
        return false;
      }
      stack[baseSp + slot] = value;
      return true;
    }
  }

  private static final class Tuple2Pat extends SlotPattern {
    private final SlotPattern a;
    private final SlotPattern b;

    Tuple2Pat(SlotPattern a, SlotPattern b) {
      this.a = a;
      this.b = b;
    }

    @Override
    boolean match(Object value, Object[] stack, int baseSp) {
      return value instanceof ElmTuple tup
          && tup.size() == 2
          && a.match(tup.get(0), stack, baseSp)
          && b.match(tup.get(1), stack, baseSp);
    }
  }

  private static final class TupleNPat extends SlotPattern {
    private final SlotPattern[] items;

    TupleNPat(SlotPattern[] items) {
      this.items = items;
    }

    @Override
    boolean match(Object value, Object[] stack, int baseSp) {
      if (!(value instanceof ElmTuple tup) || tup.size() != items.length) {
        return false;
      }
      for (int i = 0; i < items.length; i++) {
        if (!items[i].match(tup.get(i), stack, baseSp)) {
          return false;
        }
      }
      return true;
    }
  }

  private static final class Ctor0Pat extends SlotPattern {
    private final String name;

    Ctor0Pat(String name) {
      this.name = name;
    }

    @Override
    boolean match(Object value, Object[] stack, int baseSp) {
      return value instanceof ElmData data
          && data.args().length == 0
          && (data.ctor() == name || data.ctor().equals(name));
    }
  }

  private static final class Ctor1Pat extends SlotPattern {
    private final String name;
    private final SlotPattern arg0;

    Ctor1Pat(String name, SlotPattern arg0) {
      this.name = name;
      this.arg0 = arg0;
    }

    @Override
    boolean match(Object value, Object[] stack, int baseSp) {
      return value instanceof ElmData data
          && data.args().length == 1
          && (data.ctor() == name || data.ctor().equals(name))
          && arg0.match(data.arg(0), stack, baseSp);
    }
  }

  private static final class Ctor2Pat extends SlotPattern {
    private final String name;
    private final SlotPattern arg0;
    private final SlotPattern arg1;

    Ctor2Pat(String name, SlotPattern arg0, SlotPattern arg1) {
      this.name = name;
      this.arg0 = arg0;
      this.arg1 = arg1;
    }

    @Override
    boolean match(Object value, Object[] stack, int baseSp) {
      return value instanceof ElmData data
          && data.args().length == 2
          && (data.ctor() == name || data.ctor().equals(name))
          && arg0.match(data.arg(0), stack, baseSp)
          && arg1.match(data.arg(1), stack, baseSp);
    }
  }

  private static final class CtorNPat extends SlotPattern {
    private final String name;
    private final SlotPattern[] args;

    CtorNPat(String name, SlotPattern[] args) {
      this.name = name;
      this.args = args;
    }

    @Override
    boolean match(Object value, Object[] stack, int baseSp) {
      if (!(value instanceof ElmData data)
          || data.args().length != args.length
          || !(data.ctor() == name || data.ctor().equals(name))) {
        return false;
      }
      for (int i = 0; i < args.length; i++) {
        if (!args[i].match(data.arg(i), stack, baseSp)) {
          return false;
        }
      }
      return true;
    }
  }

  private static final class ConsVarVarPat extends SlotPattern {
    private final int headSlot;
    private final int tailSlot;

    ConsVarVarPat(int headSlot, int tailSlot) {
      this.headSlot = headSlot;
      this.tailSlot = tailSlot;
    }

    @Override
    boolean match(Object value, Object[] stack, int baseSp) {
      if (!(value instanceof ElmList.Cons cell)) {
        return false;
      }
      stack[baseSp + headSlot] = cell.head();
      stack[baseSp + tailSlot] = cell.tail();
      return true;
    }
  }

  private static final class ConsPat extends SlotPattern {
    private final SlotPattern head;
    private final SlotPattern tail;

    ConsPat(SlotPattern head, SlotPattern tail) {
      this.head = head;
      this.tail = tail;
    }

    @Override
    boolean match(Object value, Object[] stack, int baseSp) {
      return value instanceof ElmList.Cons cell
          && head.match(cell.head(), stack, baseSp)
          && tail.match(cell.tail(), stack, baseSp);
    }
  }

  private static final class ListPat extends SlotPattern {
    private final SlotPattern[] items;

    ListPat(SlotPattern[] items) {
      this.items = items;
    }

    @Override
    boolean match(Object value, Object[] stack, int baseSp) {
      if (!(value instanceof ElmList cur)) {
        return false;
      }
      for (SlotPattern item : items) {
        if (!(cur instanceof ElmList.Cons cell)) {
          return false;
        }
        if (!item.match(cell.head(), stack, baseSp)) {
          return false;
        }
        cur = cell.tail();
      }
      return cur instanceof ElmList.Nil;
    }
  }

  private static final class RecordPat extends SlotPattern {
    private final String[] fields;
    private final int[] slots;

    RecordPat(String[] fields, int[] slots) {
      this.fields = fields;
      this.slots = slots;
    }

    @Override
    boolean match(Object value, Object[] stack, int baseSp) {
      if (!(value instanceof ElmRecord rec)) {
        return false;
      }
      for (int i = 0; i < fields.length; i++) {
        stack[baseSp + slots[i]] = rec.get(fields[i]);
      }
      return true;
    }
  }
}
