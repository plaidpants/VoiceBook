"""Turns an onnxruntime dynamically-quantized model (MatMulInteger / ConvInteger / DynamicQuantizeLSTM)
back into a plain float32 model: weights are dequantized once, ops become MatMul / Conv / LSTM.

Used to make kitten-mini-en-v0_8-fp32 (hosted on this repo's "models" release) from sherpa-onnx's
kitten-mini-en-v0_8 (model.int8.onnx), which sounds grainy:
    pip install onnx numpy
    python dequant.py model.int8.onnx model.fp32.onnx
then pack it with the original tokens.txt and espeak-ng-data/ as kitten-mini-en-v0_8-fp32/."""
import onnx, numpy as np, sys
from onnx import numpy_helper, helper
src, dst = sys.argv[1], sys.argv[2]
m = onnx.load(src); g = m.graph
init = {t.name: t for t in g.initializer}
arr = lambda n: numpy_helper.to_array(init[n])
cons = {}
for n in g.node:
    for i in n.input: cons.setdefault(i, []).append(n)
prod = {o: n for n in g.node for o in n.output}
new_inits = {}; remove = set(); added = []

def deq(qname, scale_name, zp_name):
    q = arr(qname).astype(np.float32); s = arr(scale_name).astype(np.float32); z = arr(zp_name).astype(np.float32)
    return q, s, z

for n in list(g.node):
    if n.op_type in ('MatMulInteger', 'ConvInteger'):
        aq, wq, azp, wzp = n.input[:4]
        dql = prod[aq]; x = dql.input[0]
        base = wq[:-len('_quantized')]
        q, s, z = deq(wq, base + '_scale', wzp)
        if n.op_type == 'MatMulInteger':
            w = (q - z) * s              # scale per output column (last axis) or scalar
        else:
            shp = (-1,) + (1,) * (q.ndim - 1)
            w = (q - z.reshape(shp) if z.ndim else q - z) * (s.reshape(shp) if s.ndim else s)
        cast = cons[n.output[0]][0]; mul = cons[cast.output[0]][0]
        assert cast.op_type == 'Cast' and mul.op_type == 'Mul', (cast.op_type, mul.op_type)
        wname = base + '_fp32'; new_inits[wname] = numpy_helper.from_array(w.astype(np.float32), wname)
        if n.op_type == 'MatMulInteger':
            nn = helper.make_node('MatMul', [x, wname], [mul.output[0]], name=n.name + '_fp32')
        else:
            nn = helper.make_node('Conv', [x, wname], [mul.output[0]], name=n.name + '_fp32')
            nn.attribute.extend(n.attribute)
        added.append((n, nn)); remove.update([id(n), id(cast), id(mul)])
    elif n.op_type == 'DynamicQuantizeLSTM':
        X, Wq, Rq, B, seq, h0, c0, P, ws, wz, rs, rz = (list(n.input) + [''] * 12)[:12]
        def lw(q, s, z):
            q = arr(q).astype(np.float32); s = arr(s).astype(np.float32); z = arr(z).astype(np.float32)
            w = (q - z.reshape(-1, 1, 1)) * s.reshape(-1, 1, 1)     # [dirs, in, 4H]
            return np.transpose(w, (0, 2, 1))                       # ONNX LSTM wants [dirs, 4H, in]
        wn, rn = Wq + '_fp32', Rq + '_fp32'
        new_inits[wn] = numpy_helper.from_array(lw(Wq, ws, wz), wn)
        new_inits[rn] = numpy_helper.from_array(lw(Rq, rs, rz), rn)
        nn = helper.make_node('LSTM', [X, wn, rn, B, seq, h0, c0, P], list(n.output), name=n.name + '_fp32')
        nn.attribute.extend(n.attribute)
        added.append((n, nn)); remove.add(id(n))

nodes = []
repl = {id(a): b for a, b in added}
for n in g.node:
    if id(n) in repl: nodes.append(repl[id(n)])
    elif id(n) in remove: continue
    else: nodes.append(n)
# drop the quantization helpers nobody reads any more (repeat until nothing changes;
# subgraph inputs count as reads). Nothing else is touched, so node order stays as it was.
def reads(node_list):
    r = set()
    def walk(node):
        r.update(i for i in node.input if i)
        for a in node.attribute:
            gs = [a.g] if a.type == onnx.AttributeProto.GRAPH else list(a.graphs) if a.type == onnx.AttributeProto.GRAPHS else []
            for sg in gs:
                for sn in sg.node: walk(sn)
    for n in node_list: walk(n)
    return r | {o.name for o in g.output}
while True:
    r = reads(nodes)
    dead = [n for n in nodes if n.op_type in ('DynamicQuantizeLinear', 'Mul', 'Cast') and not any(o in r for o in n.output)]
    if not dead: break
    ids = {id(n) for n in dead}
    nodes = [n for n in nodes if id(n) not in ids]
del g.node[:]; g.node.extend(nodes)
needed = reads(nodes)
all_inits = list(g.initializer) + list(new_inits.values())
del g.initializer[:]; g.initializer.extend(t for t in all_inits if t.name in needed)
# the model no longer needs the quantization ops' opset domain, if any
onnx.save(m, dst)
import collections
print('ops left:', {k: v for k, v in collections.Counter(n.op_type for n in g.node).items() if 'Quant' in k or 'Integer' in k}, 'nodes', len(g.node))
