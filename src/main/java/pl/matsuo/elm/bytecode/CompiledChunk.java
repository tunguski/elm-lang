package pl.matsuo.elm.bytecode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import pl.matsuo.elm.ast.Pattern;
import pl.matsuo.elm.interp.Operators;
import pl.matsuo.elm.interp.RuntimeEnv;
import pl.matsuo.elm.runtime.Builtin;
import pl.matsuo.elm.runtime.ElmRecord;

/**
 * Lowered, flat-array execution plan for a {@link Chunk}. Built lazily once per chunk (for both
 * freshly-compiled and deserialized {@code .elmbc} chunks), keeping the portable {@link Chunk}
 * instruction stream untouched while giving {@link VM} a dense primitive-array interpreter with:
 *
 * <ul>
 *   <li>Dense byte opcodes (JVM {@code tableswitch}) and parallel {@code int[]}/{@code Object[]}
 *       operand arrays.
 *   <li>Lexical local-slot indexing ({@code OP_LOAD_LOCAL} / {@code OP_STORE_LOCAL}) and compiled
 *       {@link SlotPattern}s for chunks whose nested lambdas don't capture local variables, removing
 *       all {@code Scope} and {@code HashMap} allocations per call and per tail-call iteration.
 *   <li>Specialized arithmetic, comparison, cons, fused compare-and-branch, and multi-arg call
 *       opcodes.
 *   <li>Per-instruction inline caches for globals, qualified refs, constructors, record access,
 *       record updates, record layouts, operator functions, and record accessors.
 * </ul>
 */
final class CompiledChunk {

  // Dense internal opcodes (0..43) — kept contiguous for a single JVM tableswitch.
  static final byte OP_PUSH_CONST = 0;
  static final byte OP_LOAD_LOCAL = 1;
  static final byte OP_STORE_LOCAL = 2;
  static final byte OP_LOAD_GLOBAL = 3;
  static final byte OP_PUSH_VAR = 4;
  static final byte OP_PUSH_QUAL = 5;
  static final byte OP_PUSH_CTOR = 6;
  static final byte OP_MAKE_LIST = 7;
  static final byte OP_MAKE_TUPLE = 8;
  static final byte OP_MAKE_RECORD = 9;
  static final byte OP_RECORD_UPDATE_1 = 10;
  static final byte OP_RECORD_UPDATE_N = 11;
  static final byte OP_ACCESS = 12;
  static final byte OP_APPLY = 13;
  static final byte OP_CALL_2 = 14;
  static final byte OP_CALL_3 = 15;
  static final byte OP_CALL_N = 16;
  static final byte OP_ADD = 17;
  static final byte OP_SUB = 18;
  static final byte OP_MUL = 19;
  static final byte OP_INT_DIV = 20;
  static final byte OP_CONS = 21;
  static final byte OP_LT = 22;
  static final byte OP_LE = 23;
  static final byte OP_GT = 24;
  static final byte OP_GE = 25;
  static final byte OP_EQ = 26;
  static final byte OP_NEQ = 27;
  static final byte OP_BINOP = 28;
  static final byte OP_NEGATE = 29;
  static final byte OP_JUMP = 30;
  static final byte OP_JUMP_IF_FALSE = 31;
  static final byte OP_JUMP_IF_NOT_LT = 32;
  static final byte OP_JUMP_IF_NOT_LE = 33;
  static final byte OP_JUMP_IF_NOT_GT = 34;
  static final byte OP_JUMP_IF_NOT_GE = 35;
  static final byte OP_JUMP_IF_NOT_EQ = 36;
  static final byte OP_JUMP_IF_NOT_NEQ = 37;
  static final byte OP_MAKE_CLOSURE = 38;
  static final byte OP_PUSH_SCOPE = 39;
  static final byte OP_POP_SCOPE = 40;
  static final byte OP_SET_SCRUT = 41;
  static final byte OP_MATCH = 42;
  static final byte OP_MATCH_SLOT = 43;
  static final byte OP_BIND_PAT = 44;
  static final byte OP_BIND_SLOT = 45;
  static final byte OP_ERROR = 46;
  static final byte OP_TAIL_CALL = 47;
  static final byte OP_TAIL_CALL_FAST = 48;
  static final byte OP_TAIL_CALL_PAT = 49;
  static final byte OP_RETURN = 50;

  private static final ConcurrentHashMap<String, Builtin> ACCESSOR_CACHE = new ConcurrentHashMap<>();

  static Builtin cachedAccessor(String field) {
    String interned = field.intern();
    return ACCESSOR_CACHE.computeIfAbsent(
        interned,
        f -> {
          // Monomorphic (Shape, slot) IC per accessor field name.
          final ElmRecord.Shape[] lastShape = new ElmRecord.Shape[1];
          final int[] lastSlot = new int[1];
          return new Builtin(
              "." + f,
              1,
              a -> {
                ElmRecord rec = (ElmRecord) a[0];
                ElmRecord.Shape s = rec.shape();
                if (s == lastShape[0]) {
                  return rec.getAt(lastSlot[0]);
                }
                int slot = s.slotOf(f);
                if (slot >= 0) {
                  lastShape[0] = s;
                  lastSlot[0] = slot;
                  return rec.getAt(slot);
                }
                return null;
              });
        });
  }

  final String name;
  final int arity;
  final List<Pattern> params;
  final byte[] ops;
  final int[] args;
  final Object[] operands;
  final boolean fastFrame;
  final boolean allSimpleParams;
  final int[] paramSlots;
  final SlotPattern[] paramPatterns;
  final int localCount;
  final int frameSize; // localCount + maxStack
  final Set<String> freeVars;

  // Per-instruction inline caches (indexed by lowered ip).
  volatile RuntimeEnv cachedEnv;
  final Object[] envCache;
  final ElmRecord.Shape[] shapeCache;
  final int[] slotCache;
  final int[][] multiSlotCache;

  private CompiledChunk(
      String name,
      int arity,
      List<Pattern> params,
      byte[] ops,
      int[] args,
      Object[] operands,
      boolean fastFrame,
      boolean allSimpleParams,
      int[] paramSlots,
      SlotPattern[] paramPatterns,
      int localCount,
      int maxStack,
      Set<String> freeVars,
      boolean hasMultiUpdate) {
    this.name = name;
    this.arity = arity;
    this.params = params;
    this.ops = ops;
    this.args = args;
    this.operands = operands;
    this.fastFrame = fastFrame;
    this.allSimpleParams = allSimpleParams;
    this.paramSlots = paramSlots;
    this.paramPatterns = paramPatterns;
    this.localCount = localCount;
    this.frameSize = localCount + maxStack;
    this.freeVars = freeVars;
    int len = ops.length;
    this.envCache = new Object[len];
    this.shapeCache = new ElmRecord.Shape[len];
    this.slotCache = new int[len];
    this.multiSlotCache = hasMultiUpdate ? new int[len][] : null;
  }

  static CompiledChunk compile(Chunk chunk) {
    List<Instr> code = chunk.code();
    List<Pattern> params = chunk.params();
    int len = code.size();

    // Pass 1: collect all locally bound names, jump targets, and free variables.
    Set<String> allLocalNames = new HashSet<>();
    for (Pattern p : params) {
      SlotPattern.collectBoundNames(p, allLocalNames);
    }
    boolean[] isJumpTarget = new boolean[len + 1];
    for (int i = 0; i < len; i++) {
      Instr in = code.get(i);
      switch (in.op()) {
        case JUMP, JUMP_IF_FALSE -> {
          int t = in.arg();
          if (t >= 0 && t <= len) isJumpTarget[t] = true;
        }
        case MATCH -> {
          int t = in.arg();
          if (t >= 0 && t <= len) isJumpTarget[t] = true;
          SlotPattern.collectBoundNames((Pattern) in.operand(), allLocalNames);
        }
        case BIND_PAT -> SlotPattern.collectBoundNames((Pattern) in.operand(), allLocalNames);
        default -> {}
      }
    }

    // Forward lexical-scope simulation to compute freeVars and check whether any nested
    // MAKE_CLOSURE captures a local variable of this chunk.
    @SuppressWarnings("unchecked")
    List<Set<String>>[] nameScopesAt = new List[len + 1];
    Set<String> paramNames = new HashSet<>();
    for (Pattern p : params) {
      SlotPattern.collectBoundNames(p, paramNames);
    }
    List<Set<String>> initNameScopes = new ArrayList<>();
    initNameScopes.add(paramNames);
    nameScopesAt[0] = initNameScopes;

    Set<String> freeVars = new HashSet<>();
    boolean fastFrame = true;
    for (int i = 0; i < len; i++) {
      List<Set<String>> cur = nameScopesAt[i];
      if (cur == null) {
        continue;
      }
      Instr in = code.get(i);
      switch (in.op()) {
        case PUSH_SCOPE -> {
          List<Set<String>> next = shallowCopySets(cur);
          next.add(new HashSet<>());
          propagateSets(nameScopesAt, i + 1, next);
        }
        case POP_SCOPE -> {
          List<Set<String>> next = shallowCopySets(cur);
          if (!next.isEmpty()) next.remove(next.size() - 1);
          propagateSets(nameScopesAt, i + 1, next);
        }
        case BIND_PAT -> {
          List<Set<String>> next = shallowCopySets(cur);
          SlotPattern.collectBoundNames((Pattern) in.operand(), next.get(next.size() - 1));
          propagateSets(nameScopesAt, i + 1, next);
        }
        case MATCH -> {
          // Failure path sees scope BEFORE pattern bindings.
          propagateSets(nameScopesAt, in.arg(), cur);
          // Success path adds pattern bindings to the top scope.
          List<Set<String>> next = shallowCopySets(cur);
          SlotPattern.collectBoundNames((Pattern) in.operand(), next.get(next.size() - 1));
          propagateSets(nameScopesAt, i + 1, next);
        }
        case JUMP -> propagateSets(nameScopesAt, in.arg(), cur);
        case JUMP_IF_FALSE -> {
          propagateSets(nameScopesAt, in.arg(), cur);
          propagateSets(nameScopesAt, i + 1, cur);
        }
        case RETURN, TAIL_CALL, ERROR -> {}
        case PUSH_VAR -> {
          String v = (String) in.operand();
          if (!isBoundIn(cur, v)) {
            freeVars.add(v);
          }
          propagateSets(nameScopesAt, i + 1, cur);
        }
        case MAKE_CLOSURE -> {
          Chunk sub = (Chunk) in.operand();
          Set<String> subFree = sub.compiled().freeVars;
          for (String fv : subFree) {
            if (allLocalNames.contains(fv)) {
              fastFrame = false;
            }
            if (!isBoundIn(cur, fv)) {
              freeVars.add(fv);
            }
          }
          propagateSets(nameScopesAt, i + 1, cur);
        }
        default -> propagateSets(nameScopesAt, i + 1, cur);
      }
    }

    // Pass 2: if fastFrame, assign flat local slot indices via forward lexical-scope pass.
    int[] nextSlot = {0};
    boolean allSimpleParams = false;
    int[] paramSlots = null;
    SlotPattern[] paramPatterns = null;
    @SuppressWarnings("unchecked")
    List<Map<String, Integer>>[] slotScopesAt = fastFrame ? new List[len + 1] : null;
    SlotPattern[] compiledPatterns = fastFrame ? new SlotPattern[len] : null;
    int[] resolvedLocalSlot = fastFrame ? new int[len] : null;

    if (fastFrame) {
      Map<String, Integer> paramMap = new HashMap<>();
      allSimpleParams = true;
      for (Pattern p : params) {
        if (!(p instanceof Pattern.Var || p instanceof Pattern.Wildcard)) {
          allSimpleParams = false;
          break;
        }
      }
      if (allSimpleParams) {
        paramSlots = new int[params.size()];
        for (int i = 0; i < params.size(); i++) {
          Pattern p = params.get(i);
          if (p instanceof Pattern.Var v) {
            int slot = nextSlot[0]++;
            paramMap.put(v.name(), slot);
            paramSlots[i] = slot;
          } else {
            paramSlots[i] = -1;
          }
        }
      } else {
        paramPatterns = new SlotPattern[params.size()];
        for (int i = 0; i < params.size(); i++) {
          paramPatterns[i] = SlotPattern.compile(params.get(i), paramMap, nextSlot);
        }
      }
      List<Map<String, Integer>> initSlotScopes = new ArrayList<>();
      initSlotScopes.add(paramMap);
      slotScopesAt[0] = initSlotScopes;

      for (int i = 0; i < len; i++) {
        resolvedLocalSlot[i] = -1;
        List<Map<String, Integer>> cur = slotScopesAt[i];
        if (cur == null) {
          continue;
        }
        Instr in = code.get(i);
        switch (in.op()) {
          case PUSH_SCOPE -> {
            List<Map<String, Integer>> next = shallowCopyMaps(cur);
            next.add(new HashMap<>());
            propagateMaps(slotScopesAt, i + 1, next);
          }
          case POP_SCOPE -> {
            List<Map<String, Integer>> next = shallowCopyMaps(cur);
            if (!next.isEmpty()) next.remove(next.size() - 1);
            propagateMaps(slotScopesAt, i + 1, next);
          }
          case BIND_PAT -> {
            List<Map<String, Integer>> next = shallowCopyMaps(cur);
            compiledPatterns[i] =
                SlotPattern.compile((Pattern) in.operand(), next.get(next.size() - 1), nextSlot);
            propagateMaps(slotScopesAt, i + 1, next);
          }
          case MATCH -> {
            propagateMaps(slotScopesAt, in.arg(), cur);
            List<Map<String, Integer>> next = shallowCopyMaps(cur);
            compiledPatterns[i] =
                SlotPattern.compile((Pattern) in.operand(), next.get(next.size() - 1), nextSlot);
            propagateMaps(slotScopesAt, i + 1, next);
          }
          case JUMP -> propagateMaps(slotScopesAt, in.arg(), cur);
          case JUMP_IF_FALSE -> {
            propagateMaps(slotScopesAt, in.arg(), cur);
            propagateMaps(slotScopesAt, i + 1, cur);
          }
          case RETURN, TAIL_CALL, ERROR -> {}
          case PUSH_VAR -> {
            resolvedLocalSlot[i] = lookupSlot(cur, (String) in.operand());
            propagateMaps(slotScopesAt, i + 1, cur);
          }
          default -> propagateMaps(slotScopesAt, i + 1, cur);
        }
      }
    }

    // Pass 3: emit flat arrays with specialized opcodes, fused compare+jump, and NOP compaction.
    byte[] tmpOps = new byte[len];
    int[] tmpArgs = new int[len];
    Object[] tmpOperands = new Object[len];
    int[] remap = new int[len + 1];
    int out = 0;
    boolean hasMultiUpdate = false;

    for (int i = 0; i < len; i++) {
      remap[i] = out;
      Instr in = code.get(i);
      switch (in.op()) {
        case PUSH_CONST -> {
          tmpOps[out] = OP_PUSH_CONST;
          tmpOperands[out++] = in.operand();
        }
        case PUSH_VAR -> {
          if (fastFrame && resolvedLocalSlot[i] >= 0) {
            tmpOps[out] = OP_LOAD_LOCAL;
            tmpArgs[out++] = resolvedLocalSlot[i];
          } else if (fastFrame) {
            tmpOps[out] = OP_LOAD_GLOBAL;
            tmpOperands[out++] = in.operand();
          } else {
            tmpOps[out] = OP_PUSH_VAR;
            tmpOperands[out++] = in.operand();
          }
        }
        case PUSH_QUAL -> {
          tmpOps[out] = OP_PUSH_QUAL;
          tmpOperands[out++] = in.operand();
        }
        case PUSH_CTOR -> {
          tmpOps[out] = OP_PUSH_CTOR;
          tmpOperands[out++] = in.operand();
        }
        case PUSH_OPFUNC -> {
          tmpOps[out] = OP_PUSH_CONST;
          tmpOperands[out++] = Operators.asFunction((String) in.operand());
        }
        case PUSH_ACCESSOR -> {
          tmpOps[out] = OP_PUSH_CONST;
          tmpOperands[out++] = cachedAccessor((String) in.operand());
        }
        case MAKE_LIST -> {
          tmpOps[out] = OP_MAKE_LIST;
          tmpArgs[out++] = in.arg();
        }
        case MAKE_TUPLE -> {
          tmpOps[out] = OP_MAKE_TUPLE;
          tmpArgs[out++] = in.arg();
        }
        case MAKE_RECORD -> {
          tmpOps[out] = OP_MAKE_RECORD;
          tmpOperands[out++] = ElmRecord.Layout.forNames((String[]) in.operand());
        }
        case RECORD_UPDATE -> {
          String[] names = (String[]) in.operand();
          if (names.length == 1) {
            tmpOps[out] = OP_RECORD_UPDATE_1;
            tmpOperands[out++] = names[0].intern();
          } else {
            hasMultiUpdate = true;
            tmpOps[out] = OP_RECORD_UPDATE_N;
            tmpOperands[out++] = names;
          }
        }
        case ACCESS -> {
          tmpOps[out] = OP_ACCESS;
          tmpOperands[out++] = ((String) in.operand()).intern();
        }
        case APPLY -> tmpOps[out++] = OP_APPLY;
        case CALL_N -> {
          int n = in.arg();
          if (n == 2) {
            tmpOps[out++] = OP_CALL_2;
          } else if (n == 3) {
            tmpOps[out++] = OP_CALL_3;
          } else {
            tmpOps[out] = OP_CALL_N;
            tmpArgs[out++] = n;
          }
        }
        case BINOP -> {
          String op = (String) in.operand();
          // Fuse comparison + immediately following non-target JUMP_IF_FALSE.
          boolean canFuse =
              i + 1 < len
                  && !isJumpTarget[i + 1]
                  && code.get(i + 1).op() == Op.JUMP_IF_FALSE;
          byte fused = canFuse ? fusedCompareJumpOp(op) : -1;
          if (fused >= 0) {
            tmpOps[out] = fused;
            tmpArgs[out++] = code.get(i + 1).arg();
            remap[i + 1] = out;
            i++; // consume the JUMP_IF_FALSE
          } else {
            byte spec = specializedBinOp(op);
            tmpOps[out] = spec;
            if (spec == OP_BINOP) {
              tmpOperands[out] = op;
            }
            out++;
          }
        }
        case NEGATE -> tmpOps[out++] = OP_NEGATE;
        case JUMP -> {
          tmpOps[out] = OP_JUMP;
          tmpArgs[out++] = in.arg();
        }
        case JUMP_IF_FALSE -> {
          tmpOps[out] = OP_JUMP_IF_FALSE;
          tmpArgs[out++] = in.arg();
        }
        case MAKE_CLOSURE -> {
          tmpOps[out] = OP_MAKE_CLOSURE;
          tmpOperands[out++] = in.operand();
        }
        case PUSH_SCOPE -> {
          if (!fastFrame) {
            tmpOps[out++] = OP_PUSH_SCOPE;
          }
        }
        case POP_SCOPE -> {
          if (!fastFrame) {
            tmpOps[out++] = OP_POP_SCOPE;
          }
        }
        case SET_SCRUT -> tmpOps[out++] = OP_SET_SCRUT;
        case MATCH -> {
          if (fastFrame) {
            tmpOps[out] = OP_MATCH_SLOT;
            tmpArgs[out] = in.arg();
            tmpOperands[out++] = compiledPatterns[i];
          } else {
            tmpOps[out] = OP_MATCH;
            tmpArgs[out] = in.arg();
            tmpOperands[out++] = in.operand();
          }
        }
        case BIND_PAT -> {
          if (fastFrame) {
            SlotPattern sp = compiledPatterns[i];
            if (sp instanceof SlotPattern.VarPat vp) {
              tmpOps[out] = OP_STORE_LOCAL;
              tmpArgs[out++] = vp.slot;
            } else {
              tmpOps[out] = OP_BIND_SLOT;
              tmpOperands[out++] = sp;
            }
          } else {
            tmpOps[out] = OP_BIND_PAT;
            tmpOperands[out++] = in.operand();
          }
        }
        case ERROR -> {
          tmpOps[out] = OP_ERROR;
          tmpOperands[out++] = in.operand();
        }
        case TAIL_CALL -> {
          if (fastFrame) {
            tmpOps[out] = allSimpleParams ? OP_TAIL_CALL_FAST : OP_TAIL_CALL_PAT;
          } else {
            tmpOps[out] = OP_TAIL_CALL;
          }
          tmpArgs[out++] = in.arg();
        }
        case RETURN -> tmpOps[out++] = OP_RETURN;
      }
    }
    remap[len] = out;

    // Compact arrays and remap jump targets.
    byte[] finalOps = new byte[out];
    int[] finalArgs = new int[out];
    Object[] finalOperands = new Object[out];
    System.arraycopy(tmpOps, 0, finalOps, 0, out);
    System.arraycopy(tmpArgs, 0, finalArgs, 0, out);
    System.arraycopy(tmpOperands, 0, finalOperands, 0, out);
    for (int i = 0; i < out; i++) {
      switch (finalOps[i]) {
        case OP_JUMP,
            OP_JUMP_IF_FALSE,
            OP_JUMP_IF_NOT_LT,
            OP_JUMP_IF_NOT_LE,
            OP_JUMP_IF_NOT_GT,
            OP_JUMP_IF_NOT_GE,
            OP_JUMP_IF_NOT_EQ,
            OP_JUMP_IF_NOT_NEQ,
            OP_MATCH,
            OP_MATCH_SLOT ->
            finalArgs[i] = remap[finalArgs[i]];
        default -> {}
      }
    }

    int maxStack = Math.max(4, out + 2);
    return new CompiledChunk(
        chunk.name(),
        params.size(),
        params,
        finalOps,
        finalArgs,
        finalOperands,
        fastFrame,
        allSimpleParams,
        paramSlots,
        paramPatterns,
        fastFrame ? nextSlot[0] : 0,
        maxStack,
        Set.copyOf(freeVars),
        hasMultiUpdate);
  }

  private static byte specializedBinOp(String op) {
    return switch (op) {
      case "+" -> OP_ADD;
      case "-" -> OP_SUB;
      case "*" -> OP_MUL;
      case "//" -> OP_INT_DIV;
      case "::" -> OP_CONS;
      case "<" -> OP_LT;
      case "<=" -> OP_LE;
      case ">" -> OP_GT;
      case ">=" -> OP_GE;
      case "==" -> OP_EQ;
      case "/=" -> OP_NEQ;
      default -> OP_BINOP;
    };
  }

  private static byte fusedCompareJumpOp(String op) {
    return switch (op) {
      case "<" -> OP_JUMP_IF_NOT_LT;
      case "<=" -> OP_JUMP_IF_NOT_LE;
      case ">" -> OP_JUMP_IF_NOT_GT;
      case ">=" -> OP_JUMP_IF_NOT_GE;
      case "==" -> OP_JUMP_IF_NOT_EQ;
      case "/=" -> OP_JUMP_IF_NOT_NEQ;
      default -> -1;
    };
  }

  private static boolean isBoundIn(List<Set<String>> scopes, String name) {
    for (int i = scopes.size() - 1; i >= 0; i--) {
      if (scopes.get(i).contains(name)) {
        return true;
      }
    }
    return false;
  }

  private static int lookupSlot(List<Map<String, Integer>> scopes, String name) {
    for (int i = scopes.size() - 1; i >= 0; i--) {
      Integer slot = scopes.get(i).get(name);
      if (slot != null) {
        return slot;
      }
    }
    return -1;
  }

  private static List<Set<String>> shallowCopySets(List<Set<String>> src) {
    List<Set<String>> copy = new ArrayList<>(src.size() + 1);
    for (Set<String> s : src) {
      copy.add(new HashSet<>(s));
    }
    return copy;
  }

  private static void propagateSets(List<Set<String>>[] table, int idx, List<Set<String>> scopes) {
    if (idx >= 0 && idx < table.length && table[idx] == null) {
      table[idx] = scopes;
    }
  }

  private static List<Map<String, Integer>> shallowCopyMaps(List<Map<String, Integer>> src) {
    List<Map<String, Integer>> copy = new ArrayList<>(src.size() + 1);
    for (Map<String, Integer> m : src) {
      copy.add(new HashMap<>(m));
    }
    return copy;
  }

  private static void propagateMaps(
      List<Map<String, Integer>>[] table, int idx, List<Map<String, Integer>> scopes) {
    if (idx >= 0 && idx < table.length && table[idx] == null) {
      table[idx] = scopes;
    }
  }
}
