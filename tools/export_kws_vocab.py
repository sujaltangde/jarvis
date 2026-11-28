"""Export a SentencePiece unigram model (bpe.model) to 'piece<TAB>score' lines.

Used once to produce app/src/main/assets/kws/vocab.tsv, which the app uses to
tokenize custom wake phrases on-device (see KwsTokenizer.kt). Pure stdlib:
parses the protobuf by hand so no sentencepiece install is needed.
Usage: python export_kws_vocab.py bpe.model > vocab.tsv
"""
import struct
import sys


def _varint(b, i):
    r = 0
    s = 0
    while True:
        c = b[i]
        i += 1
        r |= (c & 0x7F) << s
        s += 7
        if c < 0x80:
            return r, i


def _fields(b):
    i = 0
    while i < len(b):
        k, i = _varint(b, i)
        f, t = k >> 3, k & 7
        if t == 0:
            v, i = _varint(b, i)
        elif t == 1:
            v = b[i:i + 8]
            i += 8
        elif t == 2:
            n, i = _varint(b, i)
            v = b[i:i + n]
            i += n
        elif t == 5:
            v = b[i:i + 4]
            i += 4
        else:
            raise ValueError("unsupported wire type %d" % t)
        yield f, t, v


def main(path):
    data = open(path, "rb").read()
    out = sys.stdout
    for f, t, v in _fields(data):
        if f != 1 or t != 2:
            continue
        piece, score, typ = None, 0.0, 1
        for f2, _, v2 in _fields(v):
            if f2 == 1:
                piece = v2.decode("utf-8")
            elif f2 == 2:
                score = struct.unpack("<f", v2)[0]
            elif f2 == 3:
                typ = v2
        if typ == 1:  # NORMAL pieces only
            out.write("%s\t%.6f\n" % (piece, score))


if __name__ == "__main__":
    main(sys.argv[1])
