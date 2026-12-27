"""Create a local, image-free test fixture for RetrievalEval using the bundled CLIP pair."""
import argparse
import io
from pathlib import Path

import numpy as np
import onnxruntime as ort
from PIL import Image
import pyarrow.parquet as pq

ASSETS = Path(__file__).resolve().parents[1] / 'app/src/main/assets'
WORDS = '飞机 汽车 鸟 猫 鹿 狗 青蛙 马 船 卡车 生日蛋糕 灯笼 摩托车 咖啡 眼镜 苹果 海边日落 花生 手机 西瓜'.split()


def model(name):
    options = ort.SessionOptions()
    options.intra_op_num_threads = 3
    options.log_severity_level = 3
    return ort.InferenceSession(str(ASSETS / f'{name}.onnx'), options, providers=['CPUExecutionProvider'])


def encode(session, inputs):
    # Java Math.round 的半数向正无穷舍入，不使用 numpy 的 ties-to-even。
    features = session.run(None, inputs)[0][0]
    return np.floor(features / np.linalg.norm(features) * 127 + .5).astype('i1').tobytes()


def prepare(path, offset, count, output):
    samples = pq.read_table(path, columns=['img', 'label']).slice(offset, count)
    if offset < 0 or count < 80 or len(samples) != count:
        raise ValueError('Evaluation needs a complete slice of at least 80 images')
    vocab = (ASSETS / 'vocab.txt').read_text(encoding='utf-8').split('\n')
    text, visual = model('text'), model('visual')
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open('wb') as dest:
        # 固定查询全部是汉字，因此这里不需要通用 WordPiece 切分。
        phrases = ['一张照片']
        for word in WORDS:
            phrases.extend([word, f'一张{word}的照片', f'照片中的{word}'])
        for phrase in phrases:
            ids = np.zeros((1, 52), dtype='int64')
            ids[0, :len(phrase)+2] = [101] + [vocab.index(c) for c in phrase] + [102]
            dest.write(encode(text, {'input_ids': ids, 'attention_mask': (ids != 0).astype('int64'),
                                     'token_type_ids': np.zeros_like(ids)}))
        for index, row in enumerate(samples.to_pylist(), 1):
            image = Image.open(io.BytesIO(row['img']['bytes'])).convert('RGB')
            image = image.resize((224, 224), Image.Resampling.BILINEAR)
            pixels = (np.asarray(image) / 255. - [.48145466, .4578275, .40821073]) / [.26862954, .26130258, .27577711]
            dest.write(bytes([row['label']]))
            dest.write(encode(visual, {'pixel_values': pixels.transpose(2, 0, 1)[None].astype('float32')}))
            if index % 200 == 0:
                print(index, '/', count, flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('parquet', type=Path, help='Local uoft-cs/cifar10 test parquet')
    parser.add_argument('--offset', type=int, default=4000)
    parser.add_argument('--count', type=int, default=3000)
    parser.add_argument('--out', type=Path, default=Path('out/retrieval.eval'))
    args = parser.parse_args()
    prepare(args.parquet, args.offset, args.count, args.out)
