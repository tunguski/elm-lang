package pl.matsuo.elm.interp;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.Node;
import java.util.List;
import pl.matsuo.elm.ast.Pattern;
import pl.matsuo.elm.runtime.ElmChar;
import pl.matsuo.elm.runtime.ElmData;
import pl.matsuo.elm.runtime.ElmList;
import pl.matsuo.elm.runtime.ElmRecord;
import pl.matsuo.elm.runtime.ElmTuple;

/**
 * Compiled Truffle pattern-matching nodes that bind directly into {@link VirtualFrame} slots (or
 * {@link ElmNode.Cell} boxes for mutually recursive {@code let} bindings). GraalVM partially
 * evaluates these trees into direct {@code instanceof} checks and register moves.
 */
abstract class FramePattern extends Node {

  /** Allocator callback invoked for each variable bound by a {@link Pattern}. */
  @FunctionalInterface
  interface SlotBinder {
    /** Returns {@code (slot << 1) | (isCell ? 1 : 0)} for {@code name}. */
    int bind(String name);
  }

  abstract boolean match(VirtualFrame frame, Object value);

  static FramePattern compile(Pattern p, SlotBinder binder) {
    return switch (p) {
      case Pattern.Wildcard ignored -> new WildcardPat();
      case Pattern.Unit ignored -> new WildcardPat();
      case Pattern.Var v -> {
        int encoded = binder.bind(v.name());
        int slot = encoded >>> 1;
        yield (encoded & 1) != 0 ? new CellVarPat(slot) : new VarPat(slot);
      }
      case Pattern.IntLit i -> new IntPat(i.value());
      case Pattern.StrLit s -> new StrPat(s.value());
      case Pattern.CharLit c -> new CharPat(c.codePoint());
      case Pattern.Alias a -> {
        FramePattern inner = compile(a.pattern(), binder);
        int encoded = binder.bind(a.name());
        yield new AliasPat(inner, encoded >>> 1, (encoded & 1) != 0);
      }
      case Pattern.Tuple t -> {
        List<Pattern> items = t.items();
        int n = items.size();
        FramePattern[] compiled = new FramePattern[n];
        for (int i = 0; i < n; i++) {
          compiled[i] = compile(items.get(i), binder);
        }
        yield n == 2 ? new Tuple2Pat(compiled[0], compiled[1]) : new TupleNPat(compiled);
      }
      case Pattern.Ctor c -> {
        String name = c.name().intern();
        if (name == "True") {
          yield new BoolPat(true);
        }
        if (name == "False") {
          yield new BoolPat(false);
        }
        List<Pattern> args = c.args();
        int n = args.size();
        if (n == 0) {
          yield new Ctor0Pat(name);
        }
        FramePattern[] compiled = new FramePattern[n];
        for (int i = 0; i < n; i++) {
          compiled[i] = compile(args.get(i), binder);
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
          yield new EmptyListPat();
        }
        FramePattern[] compiled = new FramePattern[items.size()];
        for (int i = 0; i < compiled.length; i++) {
          compiled[i] = compile(items.get(i), binder);
        }
        yield new ListPat(compiled);
      }
      case Pattern.Cons cs -> {
        FramePattern head = compile(cs.head(), binder);
        FramePattern tail = compile(cs.tail(), binder);
        yield new ConsPat(head, tail);
      }
      case Pattern.RecordPat r -> {
        List<String> fs = r.fields();
        int n = fs.size();
        String[] fields = new String[n];
        int[] slots = new int[n];
        boolean[] cells = new boolean[n];
        for (int i = 0; i < n; i++) {
          String f = fs.get(i).intern();
          fields[i] = f;
          int encoded = binder.bind(f);
          slots[i] = encoded >>> 1;
          cells[i] = (encoded & 1) != 0;
        }
        yield new RecordPat(fields, slots, cells);
      }
    };
  }

  static final class WildcardPat extends FramePattern {
    @Override
    boolean match(VirtualFrame frame, Object value) {
      return true;
    }
  }

  static final class VarPat extends FramePattern {
    final int slot;

    VarPat(int slot) {
      this.slot = slot;
    }

    @Override
    boolean match(VirtualFrame frame, Object value) {
      ElmNode.writeSlot(frame, slot, value);
      return true;
    }
  }

  static final class CellVarPat extends FramePattern {
    final int slot;

    CellVarPat(int slot) {
      this.slot = slot;
    }

    @Override
    boolean match(VirtualFrame frame, Object value) {
      ((ElmNode.Cell) frame.getObject(slot)).value = value;
      return true;
    }
  }

  private static final class BoolPat extends FramePattern {
    private final boolean expected;

    BoolPat(boolean expected) {
      this.expected = expected;
    }

    @Override
    boolean match(VirtualFrame frame, Object value) {
      return value instanceof Boolean b && b.booleanValue() == expected;
    }
  }

  private static final class IntPat extends FramePattern {
    private final long expected;

    IntPat(long expected) {
      this.expected = expected;
    }

    @Override
    boolean match(VirtualFrame frame, Object value) {
      return value instanceof Long l && l.longValue() == expected;
    }
  }

  private static final class StrPat extends FramePattern {
    private final String expected;

    StrPat(String expected) {
      this.expected = expected;
    }

    @Override
    boolean match(VirtualFrame frame, Object value) {
      return expected.equals(value);
    }
  }

  private static final class CharPat extends FramePattern {
    private final int codePoint;

    CharPat(int codePoint) {
      this.codePoint = codePoint;
    }

    @Override
    boolean match(VirtualFrame frame, Object value) {
      return value instanceof ElmChar ch && ch.codePoint() == codePoint;
    }
  }

  private static final class AliasPat extends FramePattern {
    @Child private FramePattern inner;
    private final int slot;
    private final boolean isCell;

    AliasPat(FramePattern inner, int slot, boolean isCell) {
      this.inner = inner;
      this.slot = slot;
      this.isCell = isCell;
    }

    @Override
    boolean match(VirtualFrame frame, Object value) {
      if (!inner.match(frame, value)) {
        return false;
      }
      if (isCell) {
        ((ElmNode.Cell) frame.getObject(slot)).value = value;
      } else {
        ElmNode.writeSlot(frame, slot, value);
      }
      return true;
    }
  }

  private static final class Tuple2Pat extends FramePattern {
    @Child private FramePattern a;
    @Child private FramePattern b;

    Tuple2Pat(FramePattern a, FramePattern b) {
      this.a = a;
      this.b = b;
    }

    @Override
    boolean match(VirtualFrame frame, Object value) {
      return value instanceof ElmTuple tup
          && tup.size() == 2
          && a.match(frame, tup.get(0))
          && b.match(frame, tup.get(1));
    }
  }

  private static final class TupleNPat extends FramePattern {
    @Children private final FramePattern[] items;

    TupleNPat(FramePattern[] items) {
      this.items = items;
    }

    @Override
    @ExplodeLoop
    boolean match(VirtualFrame frame, Object value) {
      if (!(value instanceof ElmTuple tup) || tup.size() != items.length) {
        return false;
      }
      for (int i = 0; i < items.length; i++) {
        if (!items[i].match(frame, tup.get(i))) {
          return false;
        }
      }
      return true;
    }
  }

  private static final class Ctor0Pat extends FramePattern {
    private final String name;

    Ctor0Pat(String name) {
      this.name = name;
    }

    @Override
    boolean match(VirtualFrame frame, Object value) {
      return value instanceof ElmData data
          && data.args().length == 0
          && (data.ctor() == name || data.ctor().equals(name));
    }
  }

  private static final class Ctor1Pat extends FramePattern {
    private final String name;
    @Child private FramePattern a0;

    Ctor1Pat(String name, FramePattern a0) {
      this.name = name;
      this.a0 = a0;
    }

    @Override
    boolean match(VirtualFrame frame, Object value) {
      return value instanceof ElmData data
          && data.args().length == 1
          && (data.ctor() == name || data.ctor().equals(name))
          && a0.match(frame, data.arg(0));
    }
  }

  private static final class Ctor2Pat extends FramePattern {
    private final String name;
    @Child private FramePattern a0;
    @Child private FramePattern a1;

    Ctor2Pat(String name, FramePattern a0, FramePattern a1) {
      this.name = name;
      this.a0 = a0;
      this.a1 = a1;
    }

    @Override
    boolean match(VirtualFrame frame, Object value) {
      return value instanceof ElmData data
          && data.args().length == 2
          && (data.ctor() == name || data.ctor().equals(name))
          && a0.match(frame, data.arg(0))
          && a1.match(frame, data.arg(1));
    }
  }

  private static final class CtorNPat extends FramePattern {
    private final String name;
    @Children private final FramePattern[] args;

    CtorNPat(String name, FramePattern[] args) {
      this.name = name;
      this.args = args;
    }

    @Override
    @ExplodeLoop
    boolean match(VirtualFrame frame, Object value) {
      if (!(value instanceof ElmData data)
          || data.args().length != args.length
          || !(data.ctor() == name || data.ctor().equals(name))) {
        return false;
      }
      for (int i = 0; i < args.length; i++) {
        if (!args[i].match(frame, data.arg(i))) {
          return false;
        }
      }
      return true;
    }
  }

  private static final class EmptyListPat extends FramePattern {
    @Override
    boolean match(VirtualFrame frame, Object value) {
      return value == ElmList.NIL || value instanceof ElmList.Nil;
    }
  }

  private static final class ConsPat extends FramePattern {
    @Child private FramePattern head;
    @Child private FramePattern tail;

    ConsPat(FramePattern head, FramePattern tail) {
      this.head = head;
      this.tail = tail;
    }

    @Override
    boolean match(VirtualFrame frame, Object value) {
      return value instanceof ElmList.Cons cell
          && head.match(frame, cell.head())
          && tail.match(frame, cell.tail());
    }
  }

  private static final class ListPat extends FramePattern {
    @Children private final FramePattern[] items;

    ListPat(FramePattern[] items) {
      this.items = items;
    }

    @Override
    @ExplodeLoop
    boolean match(VirtualFrame frame, Object value) {
      if (!(value instanceof ElmList cur)) {
        return false;
      }
      for (int i = 0; i < items.length; i++) {
        if (!(cur instanceof ElmList.Cons cell)) {
          return false;
        }
        if (!items[i].match(frame, cell.head())) {
          return false;
        }
        cur = cell.tail();
      }
      return cur instanceof ElmList.Nil;
    }
  }

  private static final class RecordPat extends FramePattern {
    @CompilationFinal(dimensions = 1) private final String[] fields;
    @CompilationFinal(dimensions = 1) private final int[] slots;
    @CompilationFinal(dimensions = 1) private final boolean[] cells;
    @CompilationFinal private ElmRecord.Shape cachedShape;
    @CompilationFinal(dimensions = 1) private int[] cachedRecSlots;
    @CompilationFinal private boolean megamorphic;

    RecordPat(String[] fields, int[] slots, boolean[] cells) {
      this.fields = fields;
      this.slots = slots;
      this.cells = cells;
    }

    @Override
    @ExplodeLoop
    boolean match(VirtualFrame frame, Object value) {
      if (!(value instanceof ElmRecord rec)) {
        return false;
      }
      ElmRecord.Shape shape = rec.shape();
      if (!megamorphic && shape == cachedShape) {
        for (int i = 0; i < fields.length; i++) {
          Object v = rec.getAt(cachedRecSlots[i]);
          if (cells[i]) {
            ((ElmNode.Cell) frame.getObject(slots[i])).value = v;
          } else {
            ElmNode.writeSlot(frame, slots[i], v);
          }
        }
        return true;
      }
      return matchSlow(frame, rec, shape);
    }

    @ExplodeLoop
    private boolean matchSlow(VirtualFrame frame, ElmRecord rec, ElmRecord.Shape shape) {
      if (!megamorphic) {
        CompilerDirectives.transferToInterpreterAndInvalidate();
        if (cachedShape == null) {
          int[] rSlots = new int[fields.length];
          boolean allFound = true;
          for (int i = 0; i < fields.length; i++) {
            rSlots[i] = shape.slotOf(fields[i]);
            if (rSlots[i] < 0) {
              allFound = false;
            }
          }
          if (allFound) {
            cachedShape = shape;
            cachedRecSlots = rSlots;
            for (int i = 0; i < fields.length; i++) {
              Object v = rec.getAt(rSlots[i]);
              if (cells[i]) {
                ((ElmNode.Cell) frame.getObject(slots[i])).value = v;
              } else {
                ElmNode.writeSlot(frame, slots[i], v);
              }
            }
            return true;
          }
        }
        megamorphic = true;
      }
      for (int i = 0; i < fields.length; i++) {
        Object v = rec.get(fields[i]);
        if (cells[i]) {
          ((ElmNode.Cell) frame.getObject(slots[i])).value = v;
        } else {
          ElmNode.writeSlot(frame, slots[i], v);
        }
      }
      return true;
    }
  }
}
