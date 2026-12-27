"""Prepare a local real-photo / screenshot fixture. No phone, account or personal media required."""
import argparse
import base64
import json
import math
from pathlib import Path
from urllib.request import urlretrieve

import numpy as np
from PIL import Image, ImageOps
from prepare_retrieval_eval import ASSETS, encode, model

TRAVEL = 'https://raw.githubusercontent.com/ianare/exif-samples/5332a9cf0220e9c6c93f88a187daa90808051e10/jpg/gps/'
ANDROID = 'https://raw.githubusercontent.com/android/compose-samples/924e1b5587f54f1a8b48c39aee0f30c2f503f97d/'
SHOTS = {'Reply': 'reply_phone', 'JetLagged': 'JetLagged_Full', 'JetNews': 'screenshots', 'Jetchat': 'screenshots'}
PHOTOS = 'astronaut.png camera.png chelsea.png coffee.png coins.png grass.png brick.png moon.png motorcycle_left.png rocket.jpg hubble_deep_field.jpg page.png'.split()
# 固定查询和标注在回放前确定；按能看清的主要目标标注，而非把文件名、标注词写进相册。
TARGETS = {'猫': ['chelsea'], '咖啡': ['coffee'], '宇航员': ['astronaut'], '摩托车': ['motorcycle_left'],
           '火箭': ['rocket'], '硬币': ['coins'], '月亮': ['moon'], '砖墙': ['brick'], '草地': ['grass'],
           '雕像': ['DSCN0021'], '林荫道': ['DSCN0012'], '教堂': ['DSCN0027', 'DSCN0040', 'DSCN0042'],
           '小巷': ['DSCN0025', 'DSCN0029', 'DSCN0038', 'DSCN0042'], '雪山': [], '生日蛋糕': []}
OCR = {'Taylor Brooks': 'Jetchat', 'composers': 'Jetchat', 'Kotlin': 'JetNews', 'jetnews': 'JetNews',
       'sleep time': 'JetLagged', 'Week': 'JetLagged', 'Package shipped': 'Reply', 'Paris': 'Reply'}


def tensor(image, w, h, mean, std, bgr=False):
    a = np.asarray(image.resize((w, h), Image.Resampling.BILINEAR), dtype='float32') / 255
    if bgr:
        a = a[:, :, ::-1]
    return ((a - mean) / std).transpose(2, 0, 1)[None].astype('float32')


def recognize(im, det, rec, keys):
    # 复用 Engine.ocr 的阈值、连通区域和 CTC 解码规则。桌面缩放与 Android Bitmap 可能不同。
    scale = min(1, 768 / max(im.size))
    w, h = [max(1, int(n * scale / 32 + .5)) * 32 for n in im.size]
    pixels = tensor(im, w, h, [.485, .456, .406], [.229, .224, .225], True)
    mask = det.run(None, {det.get_inputs()[0].name: pixels})[0][0, 0] >= .38
    words = []
    for y, x in zip(*np.nonzero(mask)):
        if not mask[y, x]:
            continue
        queue = [(int(x), int(y))]
        mask[y, x] = False
        for cx, cy in queue:
            for yy in range(max(0, cy-1), min(h, cy+2)):
                for xx in range(max(0, cx-1), min(w, cx+2)):
                    if mask[yy, xx]:
                        mask[yy, xx] = False
                        queue.append((xx, yy))
        xs, ys = zip(*queue)
        left, right, top, bottom = min(xs), max(xs), min(ys), max(ys)
        if len(queue) < 12 or right-left < 4 or bottom-top < 2 or bottom-top > 2*(right-left):
            continue
        pad = max(2, (bottom-top)*3//4)
        tile = im.crop((max(0, left-pad)*im.width//w, max(0, top-pad)*im.height//h,
                        min(w, right+pad+1)*im.width//w, min(h, bottom+pad+1)*im.height//h))
        inp = tensor(tile, max(32, min(960, 48*tile.width//tile.height)), 48, .5, .5, True)
        scores = rec.run(None, {rec.get_inputs()[0].name: inp})[0][0]
        last, word = -1, ''
        for row in scores:
            n = int(row.argmax())
            if n != last and 0 < n <= len(keys) and row[n] > .35:
                word += keys[n-1]
            last = n
        words.append(word)
        if len(words) >= 48:
            break
    return ' '.join(words)


def strips(im):
    small, large = sorted(im.size)
    if small < 256 or large < 1280 or large < 1.8*small:
        return
    target = min(900, int(1.35*small))
    count = min(12, max(2, math.ceil(large/target*1.18)))
    side = min(large, max(target, math.ceil(large/(1+.82*(count-1)))))
    for i in range(count):
        x = (large-side)*i//(count-1)
        yield im.crop((x, 0, x+side, small) if im.width > im.height else (0, x, small, x+side))


def main(data, cache):
    cache.mkdir(exist_ok=True, parents=True)
    files = [data / name for name in PHOTOS]
    urls = {f'DSCN{i:04}.jpg': TRAVEL+f'DSCN{i:04}.jpg' for i in (10,12,21,25,27,29,38,40,42)}
    urls.update({k+'.png': ANDROID+k+'/screenshots/'+v+'.png' for k, v in SHOTS.items()})
    for name, url in urls.items():
        path = cache / name
        if not path.exists():
            urlretrieve(url, path)
        files.append(path)
    text, visual, det, rec = [model(name) for name in ['text', 'visual', 'det', 'rec']]
    keys = (ASSETS / 'ppocr_keys_v1.txt').read_text(encoding='utf-8').splitlines() + [' ']
    # 与 Android BufferedReader 一样只按换行切分；splitlines() 会把词表中的 Unicode 分隔符也拆开。
    vocab = (ASSETS / 'vocab.txt').read_text(encoding='utf-8').split('\n')
    assert vocab.index('猫') == 4344, 'Unexpected Chinese-CLIP vocabulary'
    def vector(session, inputs):
        return base64.b64encode(encode(session, inputs)).decode('ascii')
    def prompt(phrase):
        tokens = np.zeros((1,52), dtype='int64')
        tokens[0,:len(phrase)+2] = [101]+[vocab.index(c) for c in phrase]+[102]
        return vector(text, {'input_ids': tokens, 'attention_mask': (tokens!=0).astype('int64'),
                             'token_type_ids': np.zeros_like(tokens)})
    def photo(im):
        return vector(visual, {'pixel_values': tensor(im,224,224,[.48145466,.4578275,.40821073],[.26862954,.26130258,.27577711])})
    fixture = {'items': [], 'targets': TARGETS, 'ocr': OCR, 'queries': {}}
    for term in TARGETS:
        fixture['queries'][term] = [prompt(x) for x in (term, '一张'+term+'的照片', '一张照片', '照片中的'+term)]
    for path in files:
        src = Image.open(path)
        date = src.getexif().get_ifd(34665).get(36867, '')
        im = ImageOps.exif_transpose(src).convert('RGB')
        side = min(im.size);x, y = (im.width-side)//2, (im.height-side)//2
        item = {'id': path.stem, 'date': date, 'center': photo(im.crop((x,y,x+side,y+side)))}
        if max(im.size) >= side*1.25:
            item['full'] = photo(im)
        if path.stem in SHOTS:
            item['words'] = [recognize(view, det, rec, keys) for view in (im, *strips(im))]
        fixture['items'].append(item)
    Path('out/gallery-eval.json').write_text(json.dumps(fixture, ensure_ascii=False), encoding='utf-8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('data', type=Path, help='skimage/data from scikit-image 0.25.2')
    parser.add_argument('--cache', type=Path, default=Path('out/gallery-fixtures'))
    args = parser.parse_args()
    main(args.data, args.cache)
