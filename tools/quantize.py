"""Convert the two pinned Chinese CLIP graphs to 8-bit CPU weights, outside the app."""
from pathlib import Path
import hashlib, sys, shutil
import onnxruntime as rt
from onnxruntime.quantization import quantize_dynamic, QuantType
src=Path(sys.argv[1])
out=Path('app/src/main/assets')
out.mkdir(parents=True,exist_ok=True)
for name,sha in [('vocab.txt','45bbac6b341c319adc98a532532882e91a9cefc0329aa57bac9ae761c27b291c'),('visual.onnx','411673a1bfcc3be93e88a1cff20efdbc00fbe4643151a49a9621dfc0d0fa3f5a'),('text.onnx','9374b34d74a1a78a1c94d965ad1406a69993099787703e18e98e278f1e52b272')]:
    with open(src/name,'rb') as f:
        assert hashlib.file_digest(f,'sha256').hexdigest()==sha, name
    if name.endswith('.txt'):
        shutil.copyfile(src/name,out/name)
        continue
    quantize_dynamic(src/name,out/name,op_types_to_quantize=['MatMul','Gemm','Gather'],weight_type=QuantType.QInt8)
    s=rt.InferenceSession(str(out/name),providers=['CPUExecutionProvider'])
    print(name, [(i.name,i.shape,i.type) for i in s.get_inputs()+s.get_outputs()])
