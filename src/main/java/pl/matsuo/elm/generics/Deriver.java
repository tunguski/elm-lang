package pl.matsuo.elm.generics;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import pl.matsuo.elm.ast.Decl;
import pl.matsuo.elm.ast.Expr;
import pl.matsuo.elm.ast.Pattern;
import pl.matsuo.elm.ast.Type;
import pl.matsuo.elm.error.ElmTypeError;
import pl.matsuo.elm.error.Position;
import pl.matsuo.elm.generics.ProtocolRegistry.InstanceDef;
import pl.matsuo.elm.generics.ProtocolRegistry.InstanceMatch;
import pl.matsuo.elm.generics.ProtocolRegistry.ProtocolDef;
import pl.matsuo.elm.generics.ProtocolRegistry.SynthesizedMsgUnion;
import pl.matsuo.elm.types.Ty;
import pl.matsuo.elm.types.Types;

/**
 * Type-directed expression synthesizer for {@code derive Protocol Type [using [...]]}.
 *
 * <p>Produces 100% plain standard Elm AST ({@link Expr}) from any {@link ProtocolDef} and inferred
 * target {@link Ty}, supporting:
 *
 * <ul>
 *   <li>Local {@code using [...]} overrides (including polymorphic container codecs)
 *   <li>Recursive types via the protocol's {@code lazy} hook (with cycle detection)
 *   <li>Concrete and parameterized {@code instance} declarations
 *   <li>Direct structural record folds ({@code recordStart}/{@code recordField}/{@code recordFinish})
 *   <li>Builder-capable record protocols ({@code initField}/{@code compileStart}/.../{@code
 *       wrapRecord})
 *   <li>Custom types / tagged unions ({@code unionStart}/{@code variant0..variant8}/{@code
 *       unionFinish})
 *   <li>Typed field tables ({@code kind = fieldTable})
 *   <li>Generic TEA routers ({@code kind = teaRouter} and {@code kind = teaExplicitRouter})
 * </ul>
 */
public final class Deriver {

  /** One entry from a {@code using [...]} list, paired with its inferred type. */
  public record UsingEntry(Expr expr, Ty inferredType) {}

  /** Callback interface into {@link pl.matsuo.elm.types.Infer} for looking up scoped metadata. */
  public interface Context {
    String currentModule();

    ProtocolDef resolveProtocol(String module, String name);

    List<InstanceDef> instancesOf(String canonicalProtocol);

    Decl.Union lookupUnion(String unionName);

    Ty instantiateType(Type astType, Map<String, Ty> typeVars);

    SynthesizedMsgUnion synthesizeTeaMsgUnion(Ty modelTy, Position pos);

    /** Canonical constructor reference usable in the current module. */
    Expr ctorRef(String ctorName, Position pos);
  }

  private final Context ctx;
  private final List<UsingEntry> usings;
  private final Position pos;
  private int freshCounter = 0;

  // Recursion stack: key = canonicalProtocol + ":" + tyKey(ty) -> local let-bound thunk name.
  private final Map<String, String> activeRec = new LinkedHashMap<>();
  private final Map<String, Boolean> recUsed = new LinkedHashMap<>();

  public Deriver(Context ctx, List<UsingEntry> usings, Position pos) {
    this.ctx = ctx;
    if (usings == null || usings.isEmpty()) {
      this.usings = List.of();
    } else {
      List<UsingEntry> pruned = new ArrayList<>(usings.size());
      for (UsingEntry u : usings) {
        pruned.add(new UsingEntry(u.expr(), Types.deepPrune(u.inferredType())));
      }
      this.usings = pruned;
    }
    this.pos = pos;
  }

  /** Entry point used by callers. */
  public Expr derive(ProtocolDef proto, Ty target0) {
    return deriveCore(proto, target0, "");
  }

  /** Internal helper that tracks recursion cleanly around structural derivation. */
  private Expr deriveWithRec(ProtocolDef proto, Ty target, String recKey, String path) {
    String recName = "gen_rec_" + (freshCounter++);
    activeRec.put(recKey, recName);
    recUsed.put(recKey, Boolean.FALSE);
    Expr body;
    boolean wasRecursive;
    try {
      body = deriveStructural(proto, target, path);
    } finally {
      wasRecursive = Boolean.TRUE.equals(recUsed.remove(recKey));
      activeRec.remove(recKey);
    }
    if (!wasRecursive) {
      return body;
    }
    Decl def = new Decl.Value(recName, List.of(), body, Optional.empty(), pos);
    return new Expr.Let(List.of(def), var(recName), pos);
  }

  private Expr deriveCore(ProtocolDef proto, Ty target0, String path) {
    Ty target = Types.deepPrune(target0);
    String kind = proto.kind();
    if ("fieldTable".equals(kind)) {
      return deriveFieldTable(proto, target, path);
    }
    if ("teaRouter".equals(kind)) {
      return deriveTeaRouter(proto, target, path);
    }
    if ("teaExplicitRouter".equals(kind)) {
      return deriveTeaExplicitRouter(proto, target, path);
    }

    Optional<Expr> override = findUsingOverride(proto, target);
    if (override.isPresent()) {
      return override.get();
    }

    String recKey = proto.canonicalName() + ":" + ProtocolRegistry.tyKey(target);
    if (activeRec.containsKey(recKey)) {
      if (!proto.supportsLazy()) {
        throw new ElmTypeError(
            "Cannot derive `" + proto.canonicalName() + "` for recursive type `"
                + Types.show(target) + "`" + pathSuffix(path)
                + ": protocol `" + proto.canonicalName() + "` does not define a `lazy` hook.",
            pos);
      }
      recUsed.put(recKey, Boolean.TRUE);
      return app(hook(proto, "lazy"), lam(List.of(new Pattern.Unit()), var(activeRec.get(recKey))));
    }

    Optional<InstanceMatch> instMatch =
        ProtocolRegistry.findInstance(ctx.instancesOf(proto.canonicalName()), target);
    if (instMatch.isPresent()) {
      return applyInstance(proto, instMatch.get(), path);
    }

    return deriveWithRec(proto, target, recKey, path);
  }

  // --- instance application ----------------------------------------------

  private Expr applyInstance(ProtocolDef proto, InstanceMatch match, String path) {
    InstanceDef inst = match.instance();
    Expr ref =
        inst.definingModule().equals(ctx.currentModule())
            ? new Expr.Var(null, inst.syntheticValueName(), pos)
            : new Expr.Var(inst.definingModule(), inst.syntheticValueName(), pos);
    List<String> tvars = ProtocolRegistry.patternTypeVars(inst.targetType());
    // Apply sub-instances in left-to-right order of pattern type variables.
    ProtocolDef argProto = resolveFieldProtocol(proto);
    for (String tv : tvars) {
      Ty argTy = match.typeVarBindings().get(tv);
      // For standard single-param protocols, sub-args derive under `proto` itself (unless overridden).
      ProtocolDef subProto = proto.isBuilderRecord() ? argProto : proto;
      Expr subExpr = deriveCore(subProto, argTy, appendPath(path, "type argument `" + tv + "`"));
      ref = app(ref, subExpr);
    }
    return ref;
  }

  // --- structural derivation (records & unions) --------------------------

  private Expr deriveStructural(ProtocolDef proto, Ty target, String path) {
    if (target instanceof Ty.Record rec) {
      if (rec.tail() != null) {
        throw new ElmTypeError(
            "Cannot derive `" + proto.canonicalName() + "` for open record type `"
                + Types.show(target) + "`" + pathSuffix(path)
                + ". Provide a closed record type.",
            pos);
      }
      if (proto.isBuilderRecord()) {
        return deriveBuilderRecord(proto, rec, path);
      }
      if (proto.isDirectRecord()) {
        return deriveDirectRecord(proto, rec, path);
      }
      throw new ElmTypeError(
          "Cannot derive `" + proto.canonicalName() + "` for record type `" + Types.show(target)
              + "`" + pathSuffix(path) + ": protocol `" + proto.canonicalName()
              + "` does not support records.",
          pos);
    }

    if (target instanceof Ty.Con con) {
      Decl.Union union = ctx.lookupUnion(con.name());
      if (union != null) {
        if (!proto.supportsUnion()) {
          throw new ElmTypeError(
              "Cannot derive `" + proto.canonicalName() + "` for custom type `"
                  + Types.show(target) + "`" + pathSuffix(path) + ": protocol `"
                  + proto.canonicalName() + "` does not support custom types.",
              pos);
        }
        return deriveUnion(proto, con, union, path);
      }
    }

    throw new ElmTypeError(
        "Cannot derive `" + proto.canonicalName() + "` for `" + Types.show(target) + "`"
            + pathSuffix(path) + ": no matching `instance` is in scope and `" + Types.show(target)
            + "` is not a derivable record or custom type."
            + " Add `instance " + proto.canonicalName() + " " + Types.show(target)
            + " = ...` or pass an override with `using [...]`.",
        pos);
  }

  /**
   * Direct structural record derivation:
   * {@code recordFinish (recordStart (\v0 v1 -> { f0 = v0, f1 = v1 }) |> recordField #f0 inst0 |> ...)}.
   */
  private Expr deriveDirectRecord(ProtocolDef proto, Ty.Record rec, String path) {
    ProtocolDef fieldProto = resolveFieldProtocol(proto);
    Expr ctor = recordConstructorLambda(rec);
    Expr acc = app(hook(proto, "recordStart"), ctor);
    for (var entry : rec.fields().entrySet()) {
      String fname = entry.getKey();
      Ty fty = entry.getValue();
      Expr subInst = deriveCore(fieldProto, fty, appendPath(path, "field `" + fname + "`"));
      Expr lens = fieldLensExpr(fname);
      acc = app(app(app(hook(proto, "recordField"), lens), subInst), acc);
    }
    return app(hook(proto, "recordFinish"), acc);
  }

  /**
   * Builder-capable record derivation:
   * {@code wrapRecord { f0 = initField #f0 inst0, ... } (\$fs -> compileFinish (compileStart ctor |> compileField $fs.f0 |> ...))}.
   */
  private Expr deriveBuilderRecord(ProtocolDef proto, Ty.Record rec, String path) {
    ProtocolDef fieldProto = resolveFieldProtocol(proto);
    List<Expr.Record.Field> fieldEntries = new ArrayList<>();
    for (var entry : rec.fields().entrySet()) {
      String fname = entry.getKey();
      Ty fty = entry.getValue();
      Expr subInst = deriveCore(fieldProto, fty, appendPath(path, "field `" + fname + "`"));
      Expr lens = fieldLensExpr(fname);
      Expr fieldSpec = app(app(hook(proto, "initField"), lens), subInst);
      fieldEntries.add(new Expr.Record.Field(fname, fieldSpec));
    }
    Expr fieldsRecord = new Expr.Record(fieldEntries, pos);

    String fsParam = "gen_fs";
    Expr ctor = recordConstructorLambda(rec);
    Expr acc = app(hook(proto, "compileStart"), ctor);
    for (String fname : rec.fields().keySet()) {
      Expr fsField = new Expr.RecordAccess(var(fsParam), fname, pos);
      acc = app(app(hook(proto, "compileField"), fsField), acc);
    }
    Expr compileFn = lam(List.of(new Pattern.Var(fsParam)), app(hook(proto, "compileFinish"), acc));
    return app(app(hook(proto, "wrapRecord"), fieldsRecord), compileFn);
  }

  /**
   * Custom-type (tagged union) derivation via {@code unionStart}, {@code variant0..variant8},
   * {@code unionFinish}.
   */
  private Expr deriveUnion(ProtocolDef proto, Ty.Con con, Decl.Union union, String path) {
    Map<String, Ty> typeArgs = new LinkedHashMap<>();
    for (int i = 0; i < union.params().size() && i < con.args().size(); i++) {
      typeArgs.put(union.params().get(i), con.args().get(i));
    }

    // Build the matcher lambda:
    //   \gen_on_0 gen_on_1 ... gen_val -> case gen_val of C0 gen_a0 -> gen_on_0 gen_a0 | C1 -> gen_on_1
    List<Pattern> matcherParams = new ArrayList<>();
    List<Expr.Case.Branch> branches = new ArrayList<>();
    for (int i = 0; i < union.variants().size(); i++) {
      Decl.Union.Variant v = union.variants().get(i);
      String onName = "gen_on_" + i;
      matcherParams.add(new Pattern.Var(onName));
      List<Pattern> patArgs = new ArrayList<>();
      Expr call = var(onName);
      for (int j = 0; j < v.args().size(); j++) {
        String argVar = "gen_a" + j;
        patArgs.add(new Pattern.Var(argVar));
        call = app(call, var(argVar));
      }
      Expr ctorExpr = ctx.ctorRef(v.name(), pos);
      String ctorMod = ctorExpr instanceof Expr.Ctor c ? c.module() : null;
      branches.add(new Expr.Case.Branch(new Pattern.Ctor(ctorMod, v.name(), patArgs), call));
    }
    String valParam = "gen_val";
    matcherParams.add(new Pattern.Var(valParam));
    Expr matcher = lam(matcherParams, new Expr.Case(var(valParam), branches, pos));

    ProtocolDef argProto = resolveFieldProtocol(proto);
    Expr acc = app(hook(proto, "unionStart"), matcher);
    for (Decl.Union.Variant v : union.variants()) {
      int arity = v.args().size();
      String hookName = "variant" + arity;
      if (!proto.hasHook(hookName)) {
        throw new ElmTypeError(
            "Cannot derive `" + proto.canonicalName() + "` for custom type `"
                + Types.show(con) + "`" + pathSuffix(path) + ": variant `" + v.name() + "` has "
                + arity + " argument(s), which protocol `" + proto.canonicalName()
                + "` does not support (missing hook `" + hookName + "`).",
            pos);
      }
      Expr step = app(app(hook(proto, hookName), str(v.name())), ctx.ctorRef(v.name(), pos));
      if (!proto.hookWord("variantArgs").equals("ignore")) {
        for (int j = 0; j < arity; j++) {
          Ty argTy = ctx.instantiateType(v.args().get(j), typeArgs);
          Expr subInst =
              deriveCore(argProto, argTy, appendPath(path, "variant `" + v.name() + "` arg " + (j + 1)));
          step = app(step, subInst);
        }
      }
      acc = app(step, acc);
    }
    return app(hook(proto, "unionFinish"), acc);
  }

  // --- Field.Table (`{ f0 = #f0, f1 = #f1, ... }`) -----------------------

  private Expr deriveFieldTable(ProtocolDef proto, Ty target, String path) {
    if (!(target instanceof Ty.Record rec) || rec.tail() != null) {
      throw new ElmTypeError(
          "Cannot derive `" + proto.canonicalName() + "` for `" + Types.show(target) + "`"
              + pathSuffix(path) + ": `Field.Table` requires a closed record type.",
          pos);
    }
    List<Expr.Record.Field> entries = new ArrayList<>();
    for (String fname : rec.fields().keySet()) {
      entries.add(new Expr.Record.Field(fname, fieldLensExpr(fname)));
    }
    return new Expr.Record(entries, pos);
  }

  // --- Tea.Router (`Tea.MsgOf Model` default router) ---------------------

  /**
   * Generates a mountable router factory {@code \$toParent -> Tea.makeRouter slots runFn subsFn}
   * for either a record model (routing all fields with a {@code Tea.Component} instance) or a
   * custom-type model (routing all 1-arg variants whose payload has a {@code Tea.Component}
   * instance).
   */
  private Expr deriveTeaRouter(ProtocolDef proto, Ty target, String path) {
    SynthesizedMsgUnion synth = ctx.synthesizeTeaMsgUnion(target, pos);
    String teaMod = proto.definingModule();
    String toParentParam = "gen_toParent";
    String slotsParam = "gen_slots";
    String msgParam = "gen_routeMsg";
    String modelParam = "gen_model";

    if (!synth.isUnionModel()) {
      // Record model: { left : Panel.Model, right : Panel.Model, title : String }
      List<Expr.Record.Field> slotFields = new ArrayList<>();
      List<Expr.Case.Branch> updateBranches = new ArrayList<>();
      List<Expr> subItems = new ArrayList<>();

      for (SynthesizedMsgUnion.SlotMapping slot : synth.slots()) {
        Expr compExpr = applyComponentInstance(slot.component(), path);
        Expr slotExpr =
            app(
                app(
                    app(
                        app(qualVar(teaMod, "makeSlot"), var(toParentParam)),
                        fieldLensExpr(slot.keyName())),
                    new Expr.Ctor(null, slot.ctorName(), pos)),
                compExpr);
        slotFields.add(new Expr.Record.Field(slot.keyName(), slotExpr));

        String subVar = "gen_sub";
        Expr slotAccess = new Expr.RecordAccess(var(slotsParam), slot.keyName(), pos);
        Expr runCall =
            app(
                app(
                    app(app(qualVar(teaMod, "runSlot"), var(slotsParam)), slotAccess),
                    var(subVar)),
                var(modelParam));
        updateBranches.add(
            new Expr.Case.Branch(
                new Pattern.Ctor(null, slot.ctorName(), List.of(new Pattern.Var(subVar))),
                runCall));

        subItems.add(app(app(qualVar(teaMod, "slotSubs"), slotAccess), var(modelParam)));
      }

      Expr runFn;
      if (updateBranches.isEmpty()) {
        runFn =
            lam(
                List.of(new Pattern.Var(slotsParam), new Pattern.Var(msgParam), new Pattern.Var(modelParam)),
                new Expr.Tuple(List.of(var(modelParam), qualVar("Cmd", "none")), pos));
      } else {
        runFn =
            lam(
                List.of(new Pattern.Var(slotsParam), new Pattern.Var(msgParam), new Pattern.Var(modelParam)),
                new Expr.Case(var(msgParam), updateBranches, pos));
      }
      Expr subsFn =
          lam(
              List.of(new Pattern.Var(slotsParam), new Pattern.Var(modelParam)),
              app(qualVar("Sub", "batch"), new Expr.ListLit(subItems, pos)));

      Expr routerExpr =
          app(
              app(
                  app(qualVar(teaMod, "makeRouter"), new Expr.Record(slotFields, pos)),
                  runFn),
              subsFn);
      return lam(List.of(new Pattern.Var(toParentParam)), routerExpr);
    }

    // Union model: e.g. `type StudioDoc = Notebook NbDoc | Sheet SheetDoc | Query SqlDoc`
    List<Expr.Record.Field> slotFields = new ArrayList<>();
    List<Expr.Case.Branch> updateBranches = new ArrayList<>();
    List<Expr.Case.Branch> subsBranches = new ArrayList<>();
    for (SynthesizedMsgUnion.SlotMapping slot : synth.slots()) {
      Expr compExpr = applyComponentInstance(slot.component(), path);
      Expr modelCtor = ctx.ctorRef(slot.keyName(), pos);
      String modelCtorMod = modelCtor instanceof Expr.Ctor c ? c.module() : null;
      String fieldKey = decapitalize(slot.keyName());

      // Prism-like get/set for union variant:
      // get: \m -> case m of C x -> Just x | _ -> Nothing
      // set: \x _ -> C x
      Expr slotExpr =
          app(
              app(
                  app(
                      app(
                          app(qualVar(teaMod, "makeUnionSlot"), var(toParentParam)),
                          str(slot.keyName())),
                      modelCtor),
                  new Expr.Ctor(null, slot.ctorName(), pos)),
              compExpr);
      slotFields.add(new Expr.Record.Field(fieldKey, slotExpr));

      String subVar = "gen_sub";
      String innerVar = "gen_inner";
      Expr slotAccess = new Expr.RecordAccess(var(slotsParam), fieldKey, pos);
      Expr runCall =
          app(
              app(
                  app(app(qualVar(teaMod, "runUnionSlot"), slotAccess), var(subVar)),
                  var(innerVar)),
              var(modelParam));
      updateBranches.add(
          new Expr.Case.Branch(
              new Pattern.Tuple(
                  List.of(
                      new Pattern.Ctor(null, slot.ctorName(), List.of(new Pattern.Var(subVar))),
                      new Pattern.Ctor(modelCtorMod, slot.keyName(), List.of(new Pattern.Var(innerVar))))),
              runCall));
      subsBranches.add(
          new Expr.Case.Branch(
              new Pattern.Ctor(modelCtorMod, slot.keyName(), List.of(new Pattern.Var(innerVar))),
              app(app(qualVar(teaMod, "unionSlotSubs"), slotAccess), var(innerVar))));
    }
    updateBranches.add(
        new Expr.Case.Branch(
            new Pattern.Wildcard(),
            new Expr.Tuple(List.of(var(modelParam), qualVar("Cmd", "none")), pos)));
    subsBranches.add(new Expr.Case.Branch(new Pattern.Wildcard(), qualVar("Sub", "none")));

    Expr runFn =
        lam(
            List.of(new Pattern.Var(slotsParam), new Pattern.Var(msgParam), new Pattern.Var(modelParam)),
            new Expr.Case(new Expr.Tuple(List.of(var(msgParam), var(modelParam)), pos), updateBranches, pos));
    Expr subsFn =
        lam(
            List.of(new Pattern.Var(slotsParam), new Pattern.Var(modelParam)),
            new Expr.Case(var(modelParam), subsBranches, pos));
    Expr routerExpr =
        app(
            app(app(qualVar(teaMod, "makeRouter"), new Expr.Record(slotFields, pos)), runFn),
            subsFn);
    return lam(List.of(new Pattern.Var(toParentParam)), routerExpr);
  }

  /**
   * Optional explicit-mapping router: {@code derive Tea.ExplicitRouter ( Model, Msg )} matches
   * explicit 1-arg constructors of {@code Msg} (e.g. {@code Left Panel.Msg} or {@code LeftMsg
   * Panel.Msg}) against fields of {@code Model} ({@code left : Panel.Model}) that have a {@code
   * Tea.Component} instance.
   */
  private Expr deriveTeaExplicitRouter(ProtocolDef proto, Ty target, String path) {
    if (!(target instanceof Ty.Tuple tup) || tup.items().size() != 2) {
      throw new ElmTypeError(
          "Cannot derive `" + proto.canonicalName() + "` for `" + Types.show(target)
              + "`: expected a 2-tuple `( Model, Msg )`.",
          pos);
    }
    Ty modelTy = Types.deepPrune(tup.items().get(0));
    Ty msgTy = Types.deepPrune(tup.items().get(1));
    if (!(msgTy instanceof Ty.Con msgCon)) {
      throw new ElmTypeError(
          "`Tea.ExplicitRouter` requires a custom type `Msg`, got `" + Types.show(msgTy) + "`.",
          pos);
    }
    Decl.Union msgUnion = ctx.lookupUnion(msgCon.name());
    if (msgUnion == null) {
      throw new ElmTypeError(
          "`Tea.ExplicitRouter` cannot inspect constructors of `" + msgCon.name() + "`.", pos);
    }
    Map<String, Ty> msgTypeArgs = new LinkedHashMap<>();
    for (int i = 0; i < msgUnion.params().size() && i < msgCon.args().size(); i++) {
      msgTypeArgs.put(msgUnion.params().get(i), msgCon.args().get(i));
    }

    if (modelTy instanceof Ty.Con) {
      return deriveTeaExplicitUnionRouter(proto, modelTy, msgUnion, msgTypeArgs, path);
    }
    if (!(modelTy instanceof Ty.Record rec) || rec.tail() != null) {
      throw new ElmTypeError(
          "`Tea.ExplicitRouter` requires a closed record or custom union `Model`, got `"
              + Types.show(modelTy)
              + "`.",
          pos);
    }

    String teaMod = proto.definingModule();
    List<InstanceDef> compInstances = ctx.instancesOf(teaMod + ".Component");
    String slotsParam = "gen_slots";
    String msgParam = "gen_msg";
    String modelParam = "gen_model";

    List<Expr.Record.Field> slotFields = new ArrayList<>();
    List<Expr.Case.Branch> branches = new ArrayList<>();
    List<Expr> subItems = new ArrayList<>();
    boolean matchedAllVariants = true;

    for (var fieldEntry : rec.fields().entrySet()) {
      String fieldName = fieldEntry.getKey();
      Ty fieldTy = fieldEntry.getValue();
      Optional<InstanceMatch> compMatch = ProtocolRegistry.findComponentInstance(compInstances, fieldTy);
      if (compMatch.isEmpty()) {
        continue;
      }
      // Find matching 1-arg constructor in Msg: `Field` or `FieldMsg`.
      String cap = capitalize(fieldName);
      Decl.Union.Variant matchedVariant = null;
      for (Decl.Union.Variant v : msgUnion.variants()) {
        if (v.args().size() == 1
            && (v.name().equals(cap) || v.name().equals(cap + "Msg"))) {
          matchedVariant = v;
          break;
        }
      }
      if (matchedVariant == null) {
        continue;
      }
      Expr compExpr = applyComponentInstance(compMatch.get(), path);
      Expr ctorExpr = ctx.ctorRef(matchedVariant.name(), pos);
      String ctorMod = ctorExpr instanceof Expr.Ctor c ? c.module() : null;

      Expr slotExpr =
          app(
              app(
                  app(
                      app(qualVar(teaMod, "makeSlot"), var("identity")),
                      fieldLensExpr(fieldName)),
                  ctorExpr),
              compExpr);
      slotFields.add(new Expr.Record.Field(fieldName, slotExpr));

      String subVar = "gen_sub";
      Expr slotAccess = new Expr.RecordAccess(var(slotsParam), fieldName, pos);
      Expr runCall =
          app(
              new Expr.Ctor(null, "Just", pos),
              app(
                  app(
                      app(app(qualVar(teaMod, "runSlot"), var(slotsParam)), slotAccess),
                      var(subVar)),
                  var(modelParam)));
      branches.add(
          new Expr.Case.Branch(
              new Pattern.Ctor(ctorMod, matchedVariant.name(), List.of(new Pattern.Var(subVar))),
              runCall));
      subItems.add(app(app(qualVar(teaMod, "slotSubs"), slotAccess), var(modelParam)));
    }

    if (branches.size() < msgUnion.variants().size()) {
      matchedAllVariants = false;
    }
    if (!matchedAllVariants) {
      branches.add(new Expr.Case.Branch(new Pattern.Wildcard(), new Expr.Ctor(null, "Nothing", pos)));
    }

    Expr tryRunFn =
        branches.isEmpty()
            ? lam(
                List.of(new Pattern.Var(slotsParam), new Pattern.Var(msgParam), new Pattern.Var(modelParam)),
                new Expr.Ctor(null, "Nothing", pos))
            : lam(
                List.of(new Pattern.Var(slotsParam), new Pattern.Var(msgParam), new Pattern.Var(modelParam)),
                new Expr.Case(var(msgParam), branches, pos));
    Expr subsFn =
        lam(
            List.of(new Pattern.Var(slotsParam), new Pattern.Var(modelParam)),
            app(qualVar("Sub", "batch"), new Expr.ListLit(subItems, pos)));

    return app(
        app(
            app(qualVar(teaMod, "makeExplicitRouter"), new Expr.Record(slotFields, pos)),
            tryRunFn),
        subsFn);
  }

  /**
   * Union-model explicit router: {@code derive Tea.ExplicitRouter ( StudioDoc, StudioMsg )}
   * matches each 1-arg variant of {@code StudioDoc} whose payload has a {@code Tea.Component}
   * instance against a 1-arg constructor of {@code StudioMsg} (matching by name {@code Variant} /
   * {@code VariantMsg}, or uniquely by child message type).
   */
  private Expr deriveTeaExplicitUnionRouter(
      ProtocolDef proto,
      Ty modelTy,
      Decl.Union msgUnion,
      Map<String, Ty> msgTypeArgs,
      String path) {
    SynthesizedMsgUnion synth = ctx.synthesizeTeaMsgUnion(modelTy, pos);
    String teaMod = proto.definingModule();
    String slotsParam = "gen_slots";
    String msgParam = "gen_msg";
    String modelParam = "gen_model";

    List<Expr.Record.Field> slotFields = new ArrayList<>();
    List<Expr.Case.Branch> updateBranches = new ArrayList<>();
    List<Expr.Case.Branch> subsBranches = new ArrayList<>();

    for (SynthesizedMsgUnion.SlotMapping slot : synth.slots()) {
      Decl.Union.Variant matchedVariant = null;
      for (Decl.Union.Variant v : msgUnion.variants()) {
        if (v.args().size() == 1
            && (v.name().equals(slot.keyName()) || v.name().equals(slot.keyName() + "Msg"))) {
          matchedVariant = v;
          break;
        }
      }
      if (matchedVariant == null) {
        // Fallback: unique 1-arg Msg constructor whose argument type equals the child's Msg type.
        List<Decl.Union.Variant> byType = new ArrayList<>();
        for (Decl.Union.Variant v : msgUnion.variants()) {
          if (v.args().size() == 1) {
            Ty argTy = Types.deepPrune(ctx.instantiateType(v.args().get(0), msgTypeArgs));
            if (ProtocolRegistry.tyEquals(argTy, slot.childMsgTy())) {
              byType.add(v);
            }
          }
        }
        if (byType.size() == 1) {
          matchedVariant = byType.get(0);
        }
      }
      if (matchedVariant == null) {
        continue;
      }

      String fieldKey = decapitalize(slot.keyName());
      Expr compExpr = applyComponentInstance(slot.component(), path);
      Expr modelCtor = ctx.ctorRef(slot.keyName(), pos);
      String modelCtorMod = modelCtor instanceof Expr.Ctor c ? c.module() : null;
      Expr msgCtor = ctx.ctorRef(matchedVariant.name(), pos);
      String msgCtorMod = msgCtor instanceof Expr.Ctor c ? c.module() : null;

      Expr slotExpr =
          app(
              app(
                  app(
                      app(
                          app(qualVar(teaMod, "makeUnionSlot"), var("identity")),
                          str(slot.keyName())),
                      modelCtor),
                  msgCtor),
              compExpr);
      slotFields.add(new Expr.Record.Field(fieldKey, slotExpr));

      String subVar = "gen_sub";
      String innerVar = "gen_inner";
      Expr slotAccess = new Expr.RecordAccess(var(slotsParam), fieldKey, pos);
      Expr runCall =
          app(
              new Expr.Ctor(null, "Just", pos),
              app(
                  app(
                      app(app(qualVar(teaMod, "runUnionSlot"), slotAccess), var(subVar)),
                      var(innerVar)),
                  var(modelParam)));
      updateBranches.add(
          new Expr.Case.Branch(
              new Pattern.Tuple(
                  List.of(
                      new Pattern.Ctor(msgCtorMod, matchedVariant.name(), List.of(new Pattern.Var(subVar))),
                      new Pattern.Ctor(modelCtorMod, slot.keyName(), List.of(new Pattern.Var(innerVar))))),
              runCall));
      subsBranches.add(
          new Expr.Case.Branch(
              new Pattern.Ctor(modelCtorMod, slot.keyName(), List.of(new Pattern.Var(innerVar))),
              app(app(qualVar(teaMod, "unionSlotSubs"), slotAccess), var(innerVar))));
    }

    updateBranches.add(new Expr.Case.Branch(new Pattern.Wildcard(), new Expr.Ctor(null, "Nothing", pos)));
    subsBranches.add(new Expr.Case.Branch(new Pattern.Wildcard(), qualVar("Sub", "none")));

    Expr tryRunFn =
        lam(
            List.of(new Pattern.Var(slotsParam), new Pattern.Var(msgParam), new Pattern.Var(modelParam)),
            new Expr.Case(new Expr.Tuple(List.of(var(msgParam), var(modelParam)), pos), updateBranches, pos));
    Expr subsFn =
        lam(
            List.of(new Pattern.Var(slotsParam), new Pattern.Var(modelParam)),
            new Expr.Case(var(modelParam), subsBranches, pos));

    return app(
        app(
            app(qualVar(teaMod, "makeExplicitRouter"), new Expr.Record(slotFields, pos)),
            tryRunFn),
        subsFn);
  }

  private Expr applyComponentInstance(InstanceMatch match, String path) {
    InstanceDef inst = match.instance();
    Expr ref =
        inst.definingModule().equals(ctx.currentModule())
            ? new Expr.Var(null, inst.syntheticValueName(), pos)
            : new Expr.Var(inst.definingModule(), inst.syntheticValueName(), pos);
    List<String> tvars = ProtocolRegistry.patternTypeVars(inst.targetType());
    if (tvars.isEmpty()) {
      return ref;
    }
    // Parameterized container component (e.g. `Dict k child` or `Maybe child`):
    // pass the child's Tea.Component instance for every type var that has one.
    List<InstanceDef> allComps = ctx.instancesOf(inst.canonicalProtocol());
    for (String tv : tvars) {
      Ty argTy = match.typeVarBindings().get(tv);
      Optional<InstanceMatch> sub = ProtocolRegistry.findComponentInstance(allComps, argTy);
      if (sub.isPresent()) {
        ref = app(ref, applyComponentInstance(sub.get(), appendPath(path, tv)));
      }
    }
    return ref;
  }

  // --- helpers -----------------------------------------------------------

  private ProtocolDef resolveFieldProtocol(ProtocolDef proto) {
    Expr fp = proto.hooks().get("fieldProtocol");
    if (fp instanceof Expr.Ctor c) {
      ProtocolDef resolved =
          ctx.resolveProtocol(
              c.module() != null ? c.module() : proto.definingModule(), c.name());
      if (resolved != null) {
        return resolved;
      }
    }
    return proto;
  }

  private Optional<Expr> findUsingOverride(ProtocolDef proto, Ty target) {
    for (UsingEntry u : usings) {
      Ty ut = u.inferredType();
      if (ut instanceof Ty.Con c
          && c.name().equals(proto.name())
          && c.args().size() >= 1
          && ProtocolRegistry.tyEquals(c.args().get(0), target)) {
        return Optional.of(u.expr());
      }
    }
    return Optional.empty();
  }

  private Expr hook(ProtocolDef proto, String name) {
    Expr e = proto.hooks().get(name);
    if (e == null) {
      throw new ElmTypeError(
          "Protocol `" + proto.canonicalName() + "` is missing required hook `" + name + "`.", pos);
    }
    return ProtocolRegistry.qualifyFrom(proto.definingModule(), ctx.currentModule(), e);
  }

  private Expr recordConstructorLambda(Ty.Record rec) {
    List<Pattern> params = new ArrayList<>();
    List<Expr.Record.Field> fields = new ArrayList<>();
    int i = 0;
    for (String fname : rec.fields().keySet()) {
      String pName = "gen_v" + (i++);
      params.add(new Pattern.Var(pName));
      fields.add(new Expr.Record.Field(fname, var(pName)));
    }
    return lam(params, new Expr.Record(fields, pos));
  }

  private Expr fieldLensExpr(String field) {
    return new Expr.FieldLens(field, pos);
  }

  private Expr var(String name) {
    return new Expr.Var(null, name, pos);
  }

  private Expr qualVar(String module, String name) {
    return new Expr.Var(module.equals(ctx.currentModule()) ? null : module, name, pos);
  }

  private Expr str(String value) {
    return new Expr.StrLit(value, pos);
  }

  private Expr app(Expr fn, Expr arg) {
    return new Expr.App(fn, arg, pos);
  }

  private Expr lam(List<Pattern> params, Expr body) {
    return new Expr.Lambda(params, body, pos);
  }

  private static String appendPath(String base, String step) {
    return base.isEmpty() ? step : base + " -> " + step;
  }

  private static String pathSuffix(String path) {
    return path.isEmpty() ? "" : " (in " + path + ")";
  }

  private static String capitalize(String s) {
    return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }

  private static String decapitalize(String s) {
    return s.isEmpty() ? s : Character.toLowerCase(s.charAt(0)) + s.substring(1);
  }
}
