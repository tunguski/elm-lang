"use strict";
// ---- value constructors ----
var $unit = {$:'()'};
var $nil = {$:'[]'};
var $Nothing = {$:'Nothing', _:[]};
var $LT = {$:'LT', _:[]}, $EQ = {$:'EQ', _:[]}, $GT = {$:'GT', _:[]};
function $cons(h, t){ return {$:'::', a:h, b:t}; }
function $list(arr){ var r=$nil; for (var i=arr.length-1;i>=0;i--) r=$cons(arr[i], r); return r; }
function $tuple(vs){ return {$:'#', vs:vs}; }
function $char(c){ return {$:'Char', c:c}; }
function $data(name, args){ return {$:name, _:args}; }
function $update(rec, upd){ return Object.assign({}, rec, upd); }
// ---- arity-aware functions (avoid intermediate closures on saturated calls) ----
// A multi-arg function is emitted as Fn(uncurried) — still callable curried (f(a)(b), so partial
// application and higher-order use are unchanged) but tagged with its arity and raw uncurried body.
// A call site of n args emits An(f, …): if f is an Fn of matching arity it jumps straight to the
// uncurried body (one call, no per-argument closures); otherwise it falls back to currying, so An is
// always safe on any callee (kernel builtins, parameters, partial applications, tail-call loops).
function F2(f){ var w=function(a){return function(b){return f(a,b);};}; w.f=f; w.n=2; return w; }
function F3(f){ var w=function(a){return function(b){return function(c){return f(a,b,c);};};}; w.f=f; w.n=3; return w; }
function F4(f){ var w=function(a){return function(b){return function(c){return function(d){return f(a,b,c,d);};};};}; w.f=f; w.n=4; return w; }
function F5(f){ var w=function(a){return function(b){return function(c){return function(d){return function(e){return f(a,b,c,d,e);};};};};}; w.f=f; w.n=5; return w; }
function F6(f){ var w=function(a){return function(b){return function(c){return function(d){return function(e){return function(g){return f(a,b,c,d,e,g);};};};};};}; w.f=f; w.n=6; return w; }
function A2(f,a,b){ return f.n===2?f.f(a,b):f(a)(b); }
function A3(f,a,b,c){ return f.n===3?f.f(a,b,c):f(a)(b)(c); }
function A4(f,a,b,c,d){ return f.n===4?f.f(a,b,c,d):f(a)(b)(c)(d); }
function A5(f,a,b,c,d,e){ return f.n===5?f.f(a,b,c,d,e):f(a)(b)(c)(d)(e); }
function A6(f,a,b,c,d,e,g){ return f.n===6?f.f(a,b,c,d,e,g):f(a)(b)(c)(d)(e)(g); }
function $listToArray(v){ if(v==null){throw new Error('$listToArray: got '+v+' — a non-List (likely an uninitialised top-level binding) reached a List operation');} var a=[]; while(v.$==='::'){a.push(v.a); v=v.b;} return a; }

// ---- equality & comparison ----
function $eq(x, y){
  if (x === y) return true;
  if (typeof x === 'number' || typeof x === 'boolean' || typeof x === 'string') return false;
  if (x.$ === 'Char') return y.$==='Char' && x.c === y.c;
  if (x.$ === 'Dict' || x.$ === 'Set' || x.$ === 'Array'){
    if (x.$ !== y.$ || x.a.length !== y.a.length) return false;
    for (var di=0; di<x.a.length; di++){
      if (x.$ === 'Dict'){ if(!$eq(x.a[di][0],y.a[di][0]) || !$eq(x.a[di][1],y.a[di][1])) return false; }
      else if(!$eq(x.a[di],y.a[di])) return false;
    }
    return true;
  }
  if (x.$ === '#'){ for (var i=0;i<x.vs.length;i++) if(!$eq(x.vs[i],y.vs[i])) return false; return true; }
  if (x.$ === '::' || x.$ === '[]'){
    while (x.$==='::' && y.$==='::'){ if(x===y) return true; if(!$eq(x.a,y.a)) return false; x=x.b; y=y.b; }
    return x.$ === y.$;
  }
  if (x._ !== undefined){
    if (x.$ !== y.$ || x._.length !== y._.length) return false;
    for (var j=0;j<x._.length;j++) if(!$eq(x._[j],y._[j])) return false;
    return true;
  }
  // record
  for (var k in x) if(!$eq(x[k], y[k])) return false;
  return true;
}
function $cmp(x, y){
  if (x === y) return 0;
  if (typeof x === 'number') return x<y?-1:(x>y?1:0);
  if (typeof x === 'string') return x<y?-1:(x>y?1:0);
  if (x.$ === 'Char') return x.c<y.c?-1:(x.c>y.c?1:0);
  if (x.$ === '::' || x.$ === '[]'){
    while (x.$==='::' && y.$==='::'){ var c=$cmp(x.a,y.a); if(c!==0) return c; x=x.b; y=y.b; }
    return (x.$==='::'?1:0) - (y.$==='::'?1:0);
  }
  if (x.$ === '#'){ for (var i=0;i<x.vs.length;i++){ var d=$cmp(x.vs[i],y.vs[i]); if(d!==0) return d; } return 0; }
  throw new Error('cannot compare');
}
function $append(x, y){
  if (typeof x === 'string') return x + y;
  if (x.$ === '[]') return y;
  if (y.$ === '[]') return x;
  var tmp = [];
  while (x.$ === '::'){ tmp.push(x.a); x = x.b; }
  var r = y;
  for (var i = tmp.length - 1; i >= 0; i--) r = $cons(tmp[i], r);
  return r;
}
function $compose(f, g){ return function(x){ return f(g(x)); }; }
function $ord(c){ return c<0?$LT:(c===0?$EQ:$GT); }
function $ordToInt(o){ return o.$==='LT'?-1:(o.$==='GT'?1:0); }

// ---- show (matches Show.plain in the interpreter) ----
function $showArg(x){
  var s=$show(x,true);
  if (x && typeof x==='object' && x._!==undefined && x._.length>0) return '('+s+')';
  if (typeof x==='number' && x<0) return '('+s+')';
  return s;
}
function $show(v, q){
  if (typeof v === 'number') return String(v);
  if (typeof v === 'boolean') return v ? 'True' : 'False';
  if (typeof v === 'string') return q ? '"'+v+'"' : v;
  if (typeof v === 'function') return '<function>';
  var t = v.$;
  if (t === 'Char') return q ? "'"+String.fromCodePoint(v.c)+"'" : String.fromCodePoint(v.c);
  if (t === '()') return '()';
  if (t === '::' || t === '[]'){ var a=$listToArray(v).map(function(x){return $show(x,true);}); return '['+a.join(',')+']'; }
  if (t === '#'){ return '('+v.vs.map(function(x){return $show(x,true);}).join(',')+')'; }
  if (t === 'Dict'){ return 'Dict.fromList ['+v.a.map(function(e){return '('+$show(e[0],true)+','+$show(e[1],true)+')';}).join(',')+']'; }
  if (t === 'Set'){ return 'Set.fromList ['+v.a.map(function(e){return $show(e,true);}).join(',')+']'; }
  if (t === 'Array'){ return 'Array.fromList ['+v.a.map(function(e){return $show(e,true);}).join(',')+']'; }
  if (t !== undefined){ if (v._.length===0) return t; return t+' '+v._.map($showArg).join(' '); }
  var ks=Object.keys(v);
  return '{ '+ks.map(function(k){return k+' = '+$show(v[k],true);}).join(', ')+' }';
}

// ---- Dict / Set (sorted entry arrays; toList/keys are key-sorted, matching the interpreter) ----
function $dictFind(a, k){ var lo=0, hi=a.length-1; while(lo<=hi){ var m=(lo+hi)>>1, c=$cmp(a[m][0],k); if(c<0)lo=m+1; else if(c>0)hi=m-1; else return m; } return -(lo+1); }
function $dictInsert(d, k, v){ var a=d.a.slice(), i=$dictFind(a,k); if(i>=0)a[i]=[k,v]; else a.splice(-i-1,0,[k,v]); return {$:'Dict',a:a}; }
function $setFind(a, x){ var lo=0, hi=a.length-1; while(lo<=hi){ var m=(lo+hi)>>1, c=$cmp(a[m],x); if(c<0)lo=m+1; else if(c>0)hi=m-1; else return m; } return -(lo+1); }
function $setInsert(s, x){ var a=s.a.slice(), i=$setFind(a,x); if(i<0)a.splice(-i-1,0,x); return {$:'Set',a:a}; }
// Bulk builders: sort once (O(n log n)) instead of n inserts that each copy+splice the array
// (O(n^2)). Array.sort is stable (V8/Node), so among equal keys the original order is kept — and
// Dict.fromList is last-wins (foldl insert), so we drop an entry when a later one shares its key.
function $dictFromArray(pairs){ pairs.sort(function(p,q){ return $cmp(p[0],q[0]); }); var a=[]; for(var i=0;i<pairs.length;i++){ if(i+1<pairs.length && $cmp(pairs[i][0],pairs[i+1][0])===0) continue; a.push(pairs[i]); } return {$:'Dict',a:a}; }
function $setFromArray(items){ items.sort($cmp); var a=[]; for(var i=0;i<items.length;i++){ if(i>0 && $cmp(items[i-1],items[i])===0) continue; a.push(items[i]); } return {$:'Set',a:a}; }
function $dictUnion(a, b){ var L=a.a,R=b.a,o=[],i=0,j=0; while(i<L.length&&j<R.length){ var c=$cmp(L[i][0],R[j][0]); if(c<0)o.push(L[i++]); else if(c>0)o.push(R[j++]); else {o.push(L[i++]);j++;} } while(i<L.length)o.push(L[i++]); while(j<R.length)o.push(R[j++]); return {$:'Dict',a:o}; }
function $dictIntersect(a, b){ var L=a.a,R=b.a,o=[],i=0,j=0; while(i<L.length&&j<R.length){ var c=$cmp(L[i][0],R[j][0]); if(c<0)i++; else if(c>0)j++; else {o.push(L[i++]);j++;} } return {$:'Dict',a:o}; }
function $dictDiff(a, b){ var L=a.a,R=b.a,o=[],i=0,j=0; while(i<L.length&&j<R.length){ var c=$cmp(L[i][0],R[j][0]); if(c<0)o.push(L[i++]); else if(c>0)j++; else {i++;j++;} } while(i<L.length)o.push(L[i++]); return {$:'Dict',a:o}; }
function $setUnion(a, b){ var L=a.a,R=b.a,o=[],i=0,j=0; while(i<L.length&&j<R.length){ var c=$cmp(L[i],R[j]); if(c<0)o.push(L[i++]); else if(c>0)o.push(R[j++]); else {o.push(L[i++]);j++;} } while(i<L.length)o.push(L[i++]); while(j<R.length)o.push(R[j++]); return {$:'Set',a:o}; }
function $setIntersect(a, b){ var L=a.a,R=b.a,o=[],i=0,j=0; while(i<L.length&&j<R.length){ var c=$cmp(L[i],R[j]); if(c<0)i++; else if(c>0)j++; else {o.push(L[i++]);j++;} } return {$:'Set',a:o}; }
function $setDiff(a, b){ var L=a.a,R=b.a,o=[],i=0,j=0; while(i<L.length&&j<R.length){ var c=$cmp(L[i],R[j]); if(c<0)o.push(L[i++]); else if(c>0)j++; else {i++;j++;} } while(i<L.length)o.push(L[i++]); return {$:'Set',a:o}; }
function $rx(re, g){ var k=g?'$rg':'$r'; var r=re[k]||(re[k]=new RegExp(re._[0], g?'g':'')); if(g) r.lastIndex=0; return r; }

// ---- prelude (canonical Module.name -> F2..F6 / curried function) ----
function $maybe(v){ return v===undefined?$Nothing:$data('Just',[v]); }
// A Regex.Match record from a RegExp exec result (find) or replace-callback arguments.
function $regexMatch(m, number){ var subs=[]; for(var i=1;i<m.length;i++) subs.push($maybe(m[i])); return {match:m[0], index:m.index, number:number, submatches:$list(subs)}; }
function $regexMatchOf(matchStr, index, number, groups){ return {match:matchStr, index:index, number:number, submatches:$list(groups.map($maybe))}; }
var $rt = {
  'Dict.empty': {$:'Dict',a:[]},
  'Dict.singleton': F2(function(k,v){ return {$:'Dict',a:[[k,v]]}; }),
  'Dict.insert': F3(function(k,v,d){ return $dictInsert(d,k,v); }),
  'Dict.get': F2(function(k,d){ var i=$dictFind(d.a,k); return i>=0?$data('Just',[d.a[i][1]]):$Nothing; }),
  'Dict.remove': F2(function(k,d){ var i=$dictFind(d.a,k); if(i<0)return d; var a=d.a.slice(); a.splice(i,1); return {$:'Dict',a:a}; }),
  'Dict.member': F2(function(k,d){ return $dictFind(d.a,k)>=0; }),
  'Dict.size': function(d){ return d.a.length; },
  'Dict.isEmpty': function(d){ return d.a.length===0; },
  'Dict.keys': function(d){ return $list(d.a.map(function(e){return e[0];})); },
  'Dict.values': function(d){ return $list(d.a.map(function(e){return e[1];})); },
  'Dict.toList': function(d){ return $list(d.a.map(function(e){return $tuple([e[0],e[1]]);})); },
  'Dict.fromList': function(xs){ var pairs=[]; while(xs.$==='::'){ pairs.push([xs.a.vs[0], xs.a.vs[1]]); xs=xs.b; } return $dictFromArray(pairs); },
  'Dict.foldl': F3(function(f,acc0,d){ var acc=acc0, a=d.a; for(var i=0;i<a.length;i++) acc=A3(f,a[i][0],a[i][1],acc); return acc; }),
  'Dict.foldr': F3(function(f,acc0,d){ var acc=acc0, a=d.a; for(var i=a.length-1;i>=0;i--) acc=A3(f,a[i][0],a[i][1],acc); return acc; }),
  'Dict.map': F2(function(f,d){ return {$:'Dict',a:d.a.map(function(e){return [e[0],A2(f,e[0],e[1])];})}; }),
  'Dict.filter': F2(function(f,d){ return {$:'Dict',a:d.a.filter(function(e){return A2(f,e[0],e[1]);})}; }),
  'Dict.union': F2(function(a,b){ return $dictUnion(a,b); }),
  'Dict.intersect': F2(function(a,b){ return $dictIntersect(a,b); }),
  'Dict.diff': F2(function(a,b){ return $dictDiff(a,b); }),
  'Dict.update': F3(function(k,f,d){ var i=$dictFind(d.a,k); var cur=i>=0?$data('Just',[d.a[i][1]]):$Nothing; var r=f(cur); if(r.$==='Just'){ var a=d.a.slice(); if(i>=0)a[i]=[k,r._[0]]; else a.splice(-i-1,0,[k,r._[0]]); return {$:'Dict',a:a}; } if(i<0)return d; var b=d.a.slice(); b.splice(i,1); return {$:'Dict',a:b}; }),
  'Dict.partition': F2(function(f,d){ var yes=[],no=[],a=d.a; for(var i=0;i<a.length;i++){ (A2(f,a[i][0],a[i][1])?yes:no).push(a[i]); } return $tuple([{$:'Dict',a:yes},{$:'Dict',a:no}]); }),
  'Dict.merge': F6(function(left,both,right,la,rb,acc){ var L=la.a,R=rb.a,i=0,j=0; while(i<L.length&&j<R.length){ var c=$cmp(L[i][0],R[j][0]); if(c<0){acc=A3(left,L[i][0],L[i][1],acc);i++;} else if(c>0){acc=A3(right,R[j][0],R[j][1],acc);j++;} else {acc=A4(both,L[i][0],L[i][1],R[j][1],acc);i++;j++;} } for(;i<L.length;i++)acc=A3(left,L[i][0],L[i][1],acc); for(;j<R.length;j++)acc=A3(right,R[j][0],R[j][1],acc); return acc; }),
  'Set.empty': {$:'Set',a:[]},
  'Set.singleton': function(x){ return {$:'Set',a:[x]}; },
  'Set.insert': F2(function(x,s){ return $setInsert(s,x); }),
  'Set.remove': F2(function(x,s){ var i=$setFind(s.a,x); if(i<0)return s; var a=s.a.slice(); a.splice(i,1); return {$:'Set',a:a}; }),
  'Set.member': F2(function(x,s){ return $setFind(s.a,x)>=0; }),
  'Set.size': function(s){ return s.a.length; },
  'Set.isEmpty': function(s){ return s.a.length===0; },
  'Set.toList': function(s){ return $list(s.a); },
  'Set.fromList': function(xs){ var items=[]; while(xs.$==='::'){ items.push(xs.a); xs=xs.b; } return $setFromArray(items); },
  'Set.foldl': F3(function(f,acc0,s){ var acc=acc0, a=s.a; for(var i=0;i<a.length;i++) acc=A2(f,a[i],acc); return acc; }),
  'Set.foldr': F3(function(f,acc0,s){ var acc=acc0, a=s.a; for(var i=a.length-1;i>=0;i--) acc=A2(f,a[i],acc); return acc; }),
  'Set.map': F2(function(f,s){ return $setFromArray(s.a.map(function(x){return f(x);})); }),
  'Set.filter': F2(function(f,s){ return {$:'Set',a:s.a.filter(function(x){return f(x);})}; }),
  'Set.partition': F2(function(f,s){ var yes=[],no=[],a=s.a; for(var i=0;i<a.length;i++){ (f(a[i])?yes:no).push(a[i]); } return $tuple([{$:'Set',a:yes},{$:'Set',a:no}]); }),
  'Set.union': F2(function(a,b){ return $setUnion(a,b); }),
  'Set.intersect': F2(function(a,b){ return $setIntersect(a,b); }),
  'Set.diff': F2(function(a,b){ return $setDiff(a,b); }),
  'Array.empty': {$:'Array',a:[]},
  'Array.isEmpty': function(arr){ return arr.a.length===0; },
  'Array.length': function(arr){ return arr.a.length; },
  'Array.repeat': F2(function(n,x){ var a=new Array(Math.max(0,n)); for(var i=0;i<n;i++)a[i]=x; return {$:'Array',a:a}; }),
  'Array.initialize': F2(function(n,f){ var a=new Array(Math.max(0,n)); for(var i=0;i<n;i++)a[i]=f(i); return {$:'Array',a:a}; }),
  'Array.fromList': function(xs){ return {$:'Array',a:$listToArray(xs)}; },
  'Array.toList': function(arr){ return $list(arr.a); },
  'Array.push': F2(function(x,arr){ var a=arr.a.slice(); a.push(x); return {$:'Array',a:a}; }),
  'Array.get': F2(function(i,arr){ return (i>=0&&i<arr.a.length)?$data('Just',[arr.a[i]]):$Nothing; }),
  'Array.set': F3(function(i,x,arr){ if(i<0||i>=arr.a.length)return arr; var a=arr.a.slice(); a[i]=x; return {$:'Array',a:a}; }),
  'Array.append': F2(function(a,b){ return {$:'Array',a:a.a.concat(b.a)}; }),
  'Array.map': F2(function(f,arr){ return {$:'Array',a:arr.a.map(function(x){return f(x);})}; }),
  'Array.indexedMap': F2(function(f,arr){ return {$:'Array',a:arr.a.map(function(x,i){return A2(f,i,x);})}; }),
  'Array.foldl': F3(function(f,acc0,arr){ var acc=acc0, a=arr.a; for(var i=0;i<a.length;i++) acc=A2(f,a[i],acc); return acc; }),
  'Array.foldr': F3(function(f,acc0,arr){ var acc=acc0, a=arr.a; for(var i=a.length-1;i>=0;i--) acc=A2(f,a[i],acc); return acc; }),
  'Array.slice': F3(function(from,to,arr){ var n=arr.a.length; var s=from<0?Math.max(n+from,0):Math.min(from,n); var e=to<0?Math.max(n+to,0):Math.min(to,n); return {$:'Array',a:e>s?arr.a.slice(s,e):[]}; }),
  'Array.filter': F2(function(f,arr){ return {$:'Array',a:arr.a.filter(function(x){return f(x);})}; }),
  'Array.toIndexedList': function(arr){ return $list(arr.a.map(function(x,i){return $tuple([i,x]);})); },
  'Basics.identity': function(x){ return x; },
  'Basics.always': F2(function(a,b){ return a; }),
  'Basics.never': function(n){ throw new Error('Basics.never: a Never value was somehow created'); },
  'Basics.not': function(b){ return !b; },
  'Basics.negate': function(n){ return -n; },
  'Basics.abs': function(n){ return Math.abs(n); },
  'Basics.sqrt': function(n){ return Math.sqrt(n); },
  'Basics.toFloat': function(n){ return n; },
  'Basics.round': function(n){ return Math.round(n); },
  'Basics.floor': function(n){ return Math.floor(n); },
  'Basics.ceiling': function(n){ return Math.ceil(n); },
  'Basics.truncate': function(n){ return Math.trunc(n); },
  'Basics.modBy': F2(function(m,n){ return ((n % m) + m) % m; }),
  'Basics.remainderBy': F2(function(m,n){ return n % m; }),
  'Basics.min': F2(function(a,b){ return $cmp(a,b)<=0?a:b; }),
  'Basics.max': F2(function(a,b){ return $cmp(a,b)>=0?a:b; }),
  'Basics.compare': F2(function(a,b){ return $ord($cmp(a,b)); }),
  'Basics.clamp': F3(function(lo,hi,x){ return $cmp(x,lo)<0?lo:($cmp(x,hi)>0?hi:x); }),
  'Basics.xor': F2(function(a,b){ return a !== b; }),
  'Basics.pi': Math.PI,
  'Basics.e': Math.E,
  'Basics.sin': function(n){ return Math.sin(n); },
  'Basics.cos': function(n){ return Math.cos(n); },
  'Basics.tan': function(n){ return Math.tan(n); },
  'Basics.asin': function(n){ return Math.asin(n); },
  'Basics.acos': function(n){ return Math.acos(n); },
  'Basics.atan': function(n){ return Math.atan(n); },
  'Basics.atan2': F2(function(y,x){ return Math.atan2(y,x); }),
  'Basics.logBase': F2(function(b,n){ return Math.log(n)/Math.log(b); }),
  'Basics.degrees': function(d){ return d*Math.PI/180; },
  'Basics.radians': function(r){ return r; },
  'Basics.turns': function(t){ return t*2*Math.PI; },
  'Basics.toPolar': function(p){ var x=p.vs[0],y=p.vs[1]; return $tuple([Math.sqrt(x*x+y*y), Math.atan2(y,x)]); },
  'Basics.fromPolar': function(p){ var r=p.vs[0],t=p.vs[1]; return $tuple([r*Math.cos(t), r*Math.sin(t)]); },
  'Basics.isNaN': function(n){ return isNaN(n); },
  'Basics.isInfinite': function(n){ return !isFinite(n) && !isNaN(n); },
  'List.map': F2(function(f,xs){ var o=[]; while(xs.$==='::'){ o.push(f(xs.a)); xs=xs.b; } return $list(o); }),
  'List.indexedMap': F2(function(f,xs){ var o=[],i=0; while(xs.$==='::'){ o.push(A2(f,i,xs.a)); i++; xs=xs.b; } return $list(o); }),
  'List.filter': F2(function(f,xs){ var o=[]; while(xs.$==='::'){ if(f(xs.a)) o.push(xs.a); xs=xs.b; } return $list(o); }),
  'List.foldl': F3(function(f,acc0,xs){ var acc=acc0; while(xs.$==='::'){ acc=A2(f,xs.a,acc); xs=xs.b; } return acc; }),
  'List.foldr': F3(function(f,acc0,xs){ var acc=acc0, a=$listToArray(xs); for(var i=a.length-1;i>=0;i--) acc=A2(f,a[i],acc); return acc; }),
  'List.length': function(xs){ var n=0; while(xs.$==='::'){ n++; xs=xs.b; } return n; },
  'List.reverse': function(xs){ var r=$nil; while(xs.$==='::'){ r=$cons(xs.a,r); xs=xs.b; } return r; },
  'List.member': F2(function(x,xs){ while(xs.$==='::'){ if($eq(x,xs.a)) return true; xs=xs.b; } return false; }),
  'List.append': F2(function(a,b){ return $append(a,b); }),
  'List.concat': function(xss){ var out=[]; while(xss.$==='::'){ var xs=xss.a; while(xs.$==='::'){ out.push(xs.a); xs=xs.b; } xss=xss.b; } return $list(out); },
  'List.concatMap': F2(function(f,xs){ var out=[]; while(xs.$==='::'){ var ys=f(xs.a); while(ys.$==='::'){ out.push(ys.a); ys=ys.b; } xs=xs.b; } return $list(out); }),
  'List.filterMap': F2(function(f,xs){ var out=[]; while(xs.$==='::'){ var m=f(xs.a); if(m&&m.$==='Just') out.push(m._[0]); xs=xs.b; } return $list(out); }),
  'List.map3': F4(function(f,a,b,c){ var o=[]; while(a.$==='::'&&b.$==='::'&&c.$==='::'){ o.push(A3(f,a.a,b.a,c.a)); a=a.b; b=b.b; c=c.b; } return $list(o); }),
  'List.map4': F5(function(f,a,b,c,d){ var o=[]; while(a.$==='::'&&b.$==='::'&&c.$==='::'&&d.$==='::'){ o.push(A4(f,a.a,b.a,c.a,d.a)); a=a.b; b=b.b; c=c.b; d=d.b; } return $list(o); }),
  'List.map5': F6(function(f,a,b,c,d,e){ var o=[]; while(a.$==='::'&&b.$==='::'&&c.$==='::'&&d.$==='::'&&e.$==='::'){ o.push(A5(f,a.a,b.a,c.a,d.a,e.a)); a=a.b; b=b.b; c=c.b; d=d.b; e=e.b; } return $list(o); }),
  'List.repeat': F2(function(n,x){ var r=$nil; for(var i=0;i<n;i++) r=$cons(x,r); return r; }),
  'List.all': F2(function(f,xs){ while(xs.$==='::'){ if(!f(xs.a)) return false; xs=xs.b; } return true; }),
  'List.any': F2(function(f,xs){ while(xs.$==='::'){ if(f(xs.a)) return true; xs=xs.b; } return false; }),
  'List.maximum': function(xs){ if(xs.$!=='::') return $Nothing; var m=xs.a; xs=xs.b; while(xs.$==='::'){ if($cmp(xs.a,m)>0) m=xs.a; xs=xs.b; } return $data('Just',[m]); },
  'List.minimum': function(xs){ if(xs.$!=='::') return $Nothing; var m=xs.a; xs=xs.b; while(xs.$==='::'){ if($cmp(xs.a,m)<0) m=xs.a; xs=xs.b; } return $data('Just',[m]); },
  'List.sortWith': F2(function(f,xs){ return $list($listToArray(xs).sort(function(a,b){ return $ordToInt(A2(f,a,b)); })); }),
  'List.intersperse': F2(function(sep,xs){ var o=[],first=true; while(xs.$==='::'){ if(!first)o.push(sep); o.push(xs.a); first=false; xs=xs.b; } return $list(o); }),
  'List.partition': F2(function(f,xs){ var yes=[],no=[]; while(xs.$==='::'){ (f(xs.a)?yes:no).push(xs.a); xs=xs.b; } return $tuple([$list(yes),$list(no)]); }),
  'List.unzip': function(xs){ var a=[],b=[]; while(xs.$==='::'){ a.push(xs.a.vs[0]); b.push(xs.a.vs[1]); xs=xs.b; } return $tuple([$list(a),$list(b)]); },
  'List.unzip3': function(xs){ var a=[],b=[],c=[]; while(xs.$==='::'){ a.push(xs.a.vs[0]); b.push(xs.a.vs[1]); c.push(xs.a.vs[2]); xs=xs.b; } return $tuple([$list(a),$list(b),$list(c)]); },
  'List.sum': function(xs){ var s=0; while(xs.$==='::'){ s+=xs.a; xs=xs.b; } return s; },
  'List.product': function(xs){ var p=1; while(xs.$==='::'){ p*=xs.a; xs=xs.b; } return p; },
  'List.range': F2(function(lo,hi){ var r=$nil; for(var i=hi;i>=lo;i--) r=$cons(i,r); return r; }),
  'List.head': function(xs){ return xs.$==='::'?$data('Just',[xs.a]):$Nothing; },
  'List.tail': function(xs){ return xs.$==='::'?$data('Just',[xs.b]):$Nothing; },
  'List.isEmpty': function(xs){ return xs.$==='[]'; },
  'List.take': F2(function(n,xs){ var o=[]; for(var i=0;i<n&&xs.$==='::';i++,xs=xs.b) o.push(xs.a); return $list(o); }),
  'List.drop': F2(function(n,xs){ for(var i=0;i<n&&xs.$==='::';i++) xs=xs.b; return xs; }),
  'List.singleton': function(x){ return $cons(x,$nil); },
  'List.map2': F3(function(f,xs,ys){ var o=[]; while(xs.$==='::'&&ys.$==='::'){ o.push(A2(f,xs.a,ys.a)); xs=xs.b; ys=ys.b; } return $list(o); }),
  'List.sort': function(xs){ return $list($listToArray(xs).sort($cmp)); },
  'List.sortBy': F2(function(f,xs){ var keyed=[]; while(xs.$==='::'){ keyed.push([f(xs.a), xs.a]); xs=xs.b; } keyed.sort(function(a,b){return $cmp(a[0],b[0]);}); var r=$nil; for(var i=keyed.length-1;i>=0;i--) r=$cons(keyed[i][1],r); return r; }),
  'String.isEmpty': function(s){ return s.length===0; },
  'String.length': function(s){ return s.length; },
  'String.reverse': function(s){ return s.split('').reverse().join(''); },
  'String.append': F2(function(a,b){ return a+b; }),
  'String.concat': function(xs){ return $listToArray(xs).join(''); },
  'Regex.never': $data('$Regex',['(?!)']),
  'Regex.fromString': function(s){ try { new RegExp(s); return $data('Just',[$data('$Regex',[s])]); } catch(e){ return $Nothing; } },
  'Regex.contains': F2(function(re,s){ return $rx(re,false).test(s); }),
  'Regex.split': F2(function(re,s){ return $list(s.split($rx(re,false))); }),
  'Regex.find': F2(function(re,s){ var rx=$rx(re,true),out=[],m,n=0; while((m=rx.exec(s))!==null){ out.push($regexMatch(m, ++n)); if(m.index===rx.lastIndex) rx.lastIndex++; } return $list(out); }),
  'Regex.replace': F3(function(re,f,s){ var rx=$rx(re,true),n=0; return s.replace(rx, function(){ var a=arguments; var groups=[].slice.call(a,1,a.length-2); return f($regexMatchOf(a[0], a[a.length-2], ++n, groups)); }); }),
  'String.join': F2(function(sep,xs){ return $listToArray(xs).join(sep); }),
  'String.split': F2(function(sep,s){ return $list(sep===''?s.split(''):s.split(sep)); }),
  'String.words': function(s){ var t=s.trim(); return $list(t===''?[]:t.split(/\s+/)); },
  'String.lines': function(s){ return $list(s.split('\n')); },
  'String.toUpper': function(s){ return s.toUpperCase(); },
  'String.toLower': function(s){ return s.toLowerCase(); },
  'String.trim': function(s){ return s.trim(); },
  'String.trimLeft': function(s){ return s.replace(/^\s+/, ''); },
  'String.trimRight': function(s){ return s.replace(/\s+$/, ''); },
  'String.fromInt': function(n){ return String(n); },
  'String.fromFloat': function(n){ return String(n); },
  'String.fromChar': function(c){ return String.fromCodePoint(c.c); },
  'String.toInt': function(s){ var n=parseInt(s,10); return (/^\s*-?\d+\s*$/.test(s) && !isNaN(n))?$data('Just',[n]):$Nothing; },
  'String.toFloat': function(s){ var n=parseFloat(s); return (!isNaN(n))?$data('Just',[n]):$Nothing; },
  'String.contains': F2(function(sub,s){ return s.indexOf(sub)>=0; }),
  'String.startsWith': F2(function(p,s){ return s.startsWith(p); }),
  'String.endsWith': F2(function(p,s){ return s.endsWith(p); }),
  'String.left': F2(function(n,s){ return s.slice(0,Math.max(0,n)); }),
  'String.right': F2(function(n,s){ return n<=0?'':s.slice(-n); }),
  'String.dropLeft': F2(function(n,s){ return s.slice(Math.max(0,n)); }),
  'String.dropRight': F2(function(n,s){ return n<=0?s:s.slice(0,-n); }),
  'String.repeat': F2(function(n,s){ return s.repeat(Math.max(0,n)); }),
  'String.replace': F3(function(a,b,s){ return s.split(a).join(b); }),
  'String.toList': function(s){ var o=[]; for(var ch of s) o.push($char(ch.codePointAt(0))); return $list(o); },
  'String.fromList': function(xs){ var o=[]; while(xs.$==='::'){ o.push(String.fromCodePoint(xs.a.c)); xs=xs.b; } return o.join(''); },
  'Char.toCode': function(c){ return c.c; },
  'Char.fromCode': function(n){ return $char(n); },
  'Char.toUpper': function(c){ return $char(String.fromCodePoint(c.c).toUpperCase().codePointAt(0)); },
  'Char.toLower': function(c){ return $char(String.fromCodePoint(c.c).toLowerCase().codePointAt(0)); },
  'Char.toLocaleUpper': function(c){ return $char(String.fromCodePoint(c.c).toLocaleUpperCase().codePointAt(0)); },
  'Char.toLocaleLower': function(c){ return $char(String.fromCodePoint(c.c).toLocaleLowerCase().codePointAt(0)); },
  'Char.isDigit': function(c){ return c.c>=48 && c.c<=57; },
  'Char.isUpper': function(c){ var s=String.fromCodePoint(c.c); return s!==s.toLowerCase() && s===s.toUpperCase(); },
  'Char.isLower': function(c){ var s=String.fromCodePoint(c.c); return s!==s.toUpperCase() && s===s.toLowerCase(); },
  'Char.isAlpha': function(c){ return /\p{L}/u.test(String.fromCodePoint(c.c)); },
  'Char.isAlphaNum': function(c){ return /[\p{L}\p{N}]/u.test(String.fromCodePoint(c.c)); },
  'Char.isHexDigit': function(c){ return (c.c>=48&&c.c<=57)||(c.c>=97&&c.c<=102)||(c.c>=65&&c.c<=70); },
  'Char.isOctDigit': function(c){ return c.c>=48 && c.c<=55; },
  'Char.isSpace': function(c){ return c.c===32 || (c.c>=9 && c.c<=13); },
  'Char.isPunctuation': function(c){ return (c.c>=33&&c.c<=47)||(c.c>=58&&c.c<=64)||(c.c>=91&&c.c<=96)||(c.c>=123&&c.c<=126); },
  'Char.isControl': function(c){ return c.c<32 || c.c===127; },
  'String.map': F2(function(f,s){ var o=''; for(var ch of s) o+=String.fromCodePoint(f($char(ch.codePointAt(0))).c); return o; }),
  'String.filter': F2(function(f,s){ var o=''; for(var ch of s) if(f($char(ch.codePointAt(0)))) o+=ch; return o; }),
  'String.foldl': F3(function(f,acc0,s){ var acc=acc0; for(var ch of s) acc=A2(f,$char(ch.codePointAt(0)),acc); return acc; }),
  'String.foldr': F3(function(f,acc0,s){ var acc=acc0, a=Array.from(s); for(var i=a.length-1;i>=0;i--) acc=A2(f,$char(a[i].codePointAt(0)),acc); return acc; }),
  'String.any': F2(function(f,s){ for(var ch of s) if(f($char(ch.codePointAt(0)))) return true; return false; }),
  'String.all': F2(function(f,s){ for(var ch of s) if(!f($char(ch.codePointAt(0)))) return false; return true; }),
  'String.cons': F2(function(c,s){ return String.fromCodePoint(c.c)+s; }),
  'String.uncons': function(s){ if(s.length===0) return $Nothing; var cp=s.codePointAt(0); return $data('Just',[$tuple([$char(cp), s.slice(cp>0xFFFF?2:1)])]); },
  'String.slice': F3(function(from,to,s){ var n=s.length; var a=from<0?Math.max(n+from,0):Math.min(from,n); var b=to<0?Math.max(n+to,0):Math.min(to,n); return a<b?s.slice(a,b):''; }),
  'String.padLeft': F3(function(n,c,s){ var t=n-Array.from(s).length; return t>0?String.fromCodePoint(c.c).repeat(t)+s:s; }),
  'String.padRight': F3(function(n,c,s){ var t=n-Array.from(s).length; return t>0?s+String.fromCodePoint(c.c).repeat(t):s; }),
  'String.pad': F3(function(n,c,s){ var t=n-Array.from(s).length; if(t<=0)return s; var f=String.fromCodePoint(c.c); return f.repeat(Math.ceil(t/2))+s+f.repeat(Math.floor(t/2)); }),
  'String.indexes': F2(function(sub,s){ var out=[]; if(sub.length){ var i=s.indexOf(sub); while(i>=0){ out.push(i); i=s.indexOf(sub,i+1); } } return $list(out); }),
  'String.indices': F2(function(sub,s){ var out=[]; if(sub.length){ var i=s.indexOf(sub); while(i>=0){ out.push(i); i=s.indexOf(sub,i+1); } } return $list(out); }),
  'Bitwise.and': F2(function(a,b){ return (a & b); }),
  'Bitwise.or': F2(function(a,b){ return (a | b); }),
  'Bitwise.xor': F2(function(a,b){ return (a ^ b); }),
  'Bitwise.complement': function(a){ return ~a; },
  'Bitwise.shiftLeftBy': F2(function(n,v){ return (v << n); }),
  'Bitwise.shiftRightBy': F2(function(n,v){ return (v >> n); }),
  'Bitwise.shiftRightZfBy': F2(function(n,v){ return (v >>> n); }),
  'Maybe.withDefault': F2(function(d,m){ return m.$==='Just'?m._[0]:d; }),
  'Maybe.map': F2(function(f,m){ return m.$==='Just'?$data('Just',[f(m._[0])]):m; }),
  'Maybe.andThen': F2(function(f,m){ return m.$==='Just'?f(m._[0]):m; }),
  'Maybe.map2': F3(function(f,a,b){ return (a.$==='Just'&&b.$==='Just')?$data('Just',[A2(f,a._[0],b._[0])]):$Nothing; }),
  'Maybe.map3': F4(function(f,a,b,c){ return (a.$==='Just'&&b.$==='Just'&&c.$==='Just')?$data('Just',[A3(f,a._[0],b._[0],c._[0])]):$Nothing; }),
  'Maybe.map4': F5(function(f,a,b,c,d){ return (a.$==='Just'&&b.$==='Just'&&c.$==='Just'&&d.$==='Just')?$data('Just',[A4(f,a._[0],b._[0],c._[0],d._[0])]):$Nothing; }),
  'Maybe.map5': F6(function(f,a,b,c,d,e){ return (a.$==='Just'&&b.$==='Just'&&c.$==='Just'&&d.$==='Just'&&e.$==='Just')?$data('Just',[A5(f,a._[0],b._[0],c._[0],d._[0],e._[0])]):$Nothing; }),
  'Result.withDefault': F2(function(d,r){ return r.$==='Ok'?r._[0]:d; }),
  'Result.map': F2(function(f,r){ return r.$==='Ok'?$data('Ok',[f(r._[0])]):r; }),
  'Result.map2': F3(function(f,a,b){ if(a.$==='Err')return a; if(b.$==='Err')return b; return $data('Ok',[A2(f,a._[0],b._[0])]); }),
  'Result.map3': F4(function(f,a,b,c){ if(a.$==='Err')return a; if(b.$==='Err')return b; if(c.$==='Err')return c; return $data('Ok',[A3(f,a._[0],b._[0],c._[0])]); }),
  'Result.map4': F5(function(f,a,b,c,d){ if(a.$==='Err')return a; if(b.$==='Err')return b; if(c.$==='Err')return c; if(d.$==='Err')return d; return $data('Ok',[A4(f,a._[0],b._[0],c._[0],d._[0])]); }),
  'Result.map5': F6(function(f,a,b,c,d,e){ if(a.$==='Err')return a; if(b.$==='Err')return b; if(c.$==='Err')return c; if(d.$==='Err')return d; if(e.$==='Err')return e; return $data('Ok',[A5(f,a._[0],b._[0],c._[0],d._[0],e._[0])]); }),
  'Result.mapError': F2(function(f,r){ return r.$==='Err'?$data('Err',[f(r._[0])]):r; }),
  'Result.andThen': F2(function(f,r){ return r.$==='Ok'?f(r._[0]):r; }),
  'Result.toMaybe': function(r){ return r.$==='Ok'?$data('Just',[r._[0]]):$Nothing; },
  'Result.fromMaybe': F2(function(x,m){ return m.$==='Just'?$data('Ok',[m._[0]]):$data('Err',[x]); }),
  'Tuple.pair': F2(function(a,b){ return $tuple([a,b]); }),
  'Tuple.first': function(t){ return t.vs[0]; },
  'Tuple.second': function(t){ return t.vs[1]; },
  'Tuple.mapFirst': F2(function(f,t){ return $tuple([f(t.vs[0]), t.vs[1]]); }),
  'Tuple.mapSecond': F2(function(f,t){ return $tuple([t.vs[0], f(t.vs[1])]); }),
  'Tuple.mapBoth': F3(function(f,g,t){ return $tuple([f(t.vs[0]), g(t.vs[1])]); }),
  'Debug.toString': function(v){ return $show(v,true); },
  'Debug.todo': function(m){ throw new Error('TODO: ' + m); },
  'Debug.log': F2(function(m,v){ console.log(m + ': ' + $show(v,true)); return v; })
};
function $g(name){ var v=$rt[name]; if (v===undefined) throw new Error('Unbound: '+name); return v; }
// $a resolves a lazily-chunked app symbol `_$tag$name` at call time. In a classic browser <script>
// the bundle's top-level `var`s are global properties, so a chunk script loaded later populates the
// same namespace the base reads. A clear error fires if the chunk isn't loaded yet (the loader is
// meant to fetch it first). Code-split builds only — a normal build never emits an $a reference.
var $self = (typeof globalThis!=='undefined') ? globalThis : (typeof window!=='undefined' ? window : this);
function $a(tag,name){ var v=$self['_$'+tag+'$'+name]; if (v===undefined) throw new Error('Chunk not loaded: '+tag+'.'+name); return v; }
// Json.Encode (pure, lives in the kernel so it works under Node too): a Value is a native JS
// value and encode is JSON.stringify.
$rt['Json.Encode.int']=function(n){ return n; };
$rt['Json.Encode.float']=function(n){ return n; };
$rt['Json.Encode.string']=function(s){ return s; };
$rt['Json.Encode.bool']=function(b){ return b; };
$rt['Json.Encode.null']=null;
$rt['Json.Encode.list']=F2(function(f,xs){ var o=[]; while(xs.$==='::'){ o.push(f(xs.a)); xs=xs.b; } return o; });
$rt['Json.Encode.array']=F2(function(f,arr){ return arr.a.map(function(x){ return f(x); }); });
$rt['Json.Encode.object']=function(pairs){ var o={}; while(pairs.$==='::'){ o[pairs.a.vs[0]]=pairs.a.vs[1]; pairs=pairs.b; } return o; };
$rt['Json.Encode.dict']=F3(function(toKey,toVal,d){ var o={}, a=d.a; for(var i=0;i<a.length;i++){ o[toKey(a[i][0])]=toVal(a[i][1]); } return o; });
$rt['Json.Encode.set']=F2(function(toVal,s){ return s.a.map(function(x){ return toVal(x); }); });
$rt['Json.Encode.encode']=F2(function(indent,v){ return JSON.stringify(v, null, indent); });
