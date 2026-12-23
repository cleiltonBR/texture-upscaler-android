"""Leitura de pesos .pth SOMENTE como dados (sem executar pickle).

Parse do formato zip do PyTorch (data.pkl + storages) com unpickler
restrito: find_class so resolve reconstrutores de tensor/armazenamento
e OrderedDict. Qualquer outra classe aborta a leitura.
"""
import io
import pickle
import zipfile
from collections import OrderedDict


class StorageRef:
    def __init__(self, key, dtype, numel):
        self.key = key
        self.dtype = dtype
        self.numel = numel


class TensorRef:
    def __init__(self, storage, offset, shape, stride):
        self.storage = storage
        self.offset = offset
        self.shape = tuple(shape)
        self.stride = tuple(stride) if stride else None


def _rebuild_tensor_v2(storage, offset, size, stride, *rest):
    return TensorRef(storage, offset, size, stride)


def _rebuild_tensor(storage, offset, size, stride=None):
    return TensorRef(storage, offset, size, stride)


def _rebuild_parameter(data, *rest):
    return data


def _rebuild_parameter_with_state(data, *rest):
    return data


def _storage_marker(name):
    # Classe-marcador inerte: o pickle referencia torch.*Storage apenas
    # como etiqueta do tipo no persistent_id. Nunca instanciamos torch.
    return type(name, (), {})


_STORAGE_NAMES = [
    "FloatStorage", "HalfStorage", "DoubleStorage", "LongStorage",
    "IntStorage", "ShortStorage", "CharStorage", "ByteStorage",
    "BoolStorage", "BFloat16Storage", "UntypedStorage", "TypedStorage",
]

_ALLOWED = {
    **{("torch", n): _storage_marker(n) for n in _STORAGE_NAMES},
    **{("torch.storage", n): _storage_marker(n) for n in _STORAGE_NAMES},
    ("collections", "OrderedDict"): OrderedDict,
    ("typing", "OrderedDict"): OrderedDict,
    ("torch._utils", "_rebuild_tensor_v2"): _rebuild_tensor_v2,
    ("torch._utils", "_rebuild_tensor"): _rebuild_tensor,
    ("torch._utils", "_rebuild_parameter"): _rebuild_parameter,
    ("torch._utils", "_rebuild_parameter_with_state"): _rebuild_parameter_with_state,
}


class _RestrictedUnpickler(pickle.Unpickler):
    def __init__(self, file, storages):
        super().__init__(file)
        self._storages = storages  # key -> (dtype, numel)

    def find_class(self, module, name):
        fn = _ALLOWED.get((module, name))
        if fn is None:
            raise ValueError(f"classe nao permitida no pickle: {module}.{name}")
        return fn

    def persistent_load(self, pid):
        # pid: ('storage', storage_type, key, location, numel)
        if not (isinstance(pid, tuple) and len(pid) >= 5 and pid[0] == "storage"):
            raise ValueError(f"persistent_id nao suportado: {pid!r}")
        _, storage_type, key, _loc, numel = pid[:5]
        dtype = _dtype_of_storage_type(storage_type)
        self._storages[str(key)] = (dtype, numel)
        return StorageRef(str(key), dtype, numel)


def _dtype_of_storage_type(storage_type):
    name = getattr(storage_type, "__name__", str(storage_type))
    table = {
        "FloatStorage": "float32",
        "HalfStorage": "float16",
        "DoubleStorage": "float64",
        "LongStorage": "int64",
        "IntStorage": "int32",
        "ShortStorage": "int16",
        "CharStorage": "int8",
        "ByteStorage": "uint8",
        "BoolStorage": "bool",
        "BFloat16Storage": "bfloat16",
        "UntypedStorage": "uint8",
        "TypedStorage": "uint8",
    }
    if name not in table:
        raise ValueError(f"tipo de storage desconhecido: {name}")
    return table[name]


class PthWeights:
    """Pesos de um .pth zip: state dict nome -> TensorRef + leitura bruta."""

    def __init__(self, path):
        self.path = path
        self._zip = zipfile.ZipFile(path)
        names = self._zip.namelist()
        pkl_names = [n for n in names if n.endswith("data.pkl")]
        if not pkl_names:
            raise ValueError(f"sem data.pkl (formato legado nao suportado): {names[:5]}")
        self._prefix = pkl_names[0][: -len("data.pkl")]
        storages = {}
        raw = self._zip.read(pkl_names[0])
        obj = _RestrictedUnpickler(io.BytesIO(raw), storages).load()
        self.root = obj
        self.storages = storages

    def state_dict(self):
        """Retorna (nome_da_chave, dict nome->TensorRef). Prefere params_ema."""
        root = self.root
        if isinstance(root, dict) and root and all(
            isinstance(v, TensorRef) for v in root.values()
        ):
            return "(raiz)", root
        if isinstance(root, dict):
            for key in ("params_ema", "params", "state_dict", "model", "netG", "G"):
                sub = root.get(key)
                if isinstance(sub, dict) and sub and all(
                    isinstance(v, TensorRef) for v in sub.values()
                ):
                    return key, sub
            # qualquer sub-dict de tensores
            for key, sub in root.items():
                if isinstance(sub, dict) and sub and all(
                    isinstance(v, TensorRef) for v in sub.values()
                ):
                    return key, sub
        raise ValueError(f"state dict nao reconhecido: tipo {type(root)}")

    def read_storage(self, key):
        return self._zip.read(f"{self._prefix}data/{key}")

    def tensor_numpy(self, ref):
        """Materializa um tensor como numpy float32 contiguo (copia)."""
        import numpy as np

        raw = self.read_storage(ref.storage.key)
        dtype = np.dtype(ref.storage.dtype)
        arr = np.frombuffer(raw, dtype=dtype)
        offset = ref.offset
        shape = ref.shape
        if ref.stride:
            strides = tuple(s * dtype.itemsize for s in ref.stride)
            view = np.lib.stride_tricks.as_strided(
                arr[offset:], shape=shape, strides=strides
            )
            out = np.array(view, dtype=np.float32)
        else:
            numel = int(np.prod(shape)) if shape else 1
            out = np.array(arr[offset:offset + numel].reshape(shape), dtype=np.float32)
        return np.ascontiguousarray(out)


class LegacyPthWeights:
    """Formato legado do PyTorch (pickle + storages crus no fim).

    Mesmo unpickler restrito: so reconstrutores de tensor e OrderedDict.
    Os storages sao lidos como bytes crus apos o pickle, na ordem das
    chaves ordenadas (como o torch faz no _legacy_load).
    """

    def __init__(self, path):
        self.path = path
        self._file = open(path, "rb")
        f = self._file
        storages = {}
        unpickler = lambda: _RestrictedUnpickler(f, storages)
        magic = unpickler().load()
        if magic != 119547037146038801333356:
            raise ValueError(f"magic legado inesperado: {magic!r}")
        _protocol = unpickler().load()
        _sys_info = unpickler().load()
        self.root = unpickler().load()
        self.storages = storages
        # apos o objeto vem um pickle com a lista de chaves dos storages,
        # na ordem em que os dados crus foram escritos
        storage_keys = unpickler().load()
        if not (isinstance(storage_keys, list)
                and all(isinstance(k, str) for k in storage_keys)):
            raise ValueError(f"lista de storages inesperada: {type(storage_keys)}")
        self._storage_order = storage_keys
        self._data_start = f.tell()
        self._offsets = {}
        pos = self._data_start
        sizes = {"float32": 4, "float16": 2, "float64": 8, "int64": 8,
                 "int32": 4, "int16": 2, "int8": 1, "uint8": 1, "bool": 1,
                 "bfloat16": 2}
        for key in self._storage_order:
            dtype, numel = storages[key]
            # cada storage legado: int64 com o numel + dados crus
            self._offsets[key] = (pos + 8, numel * sizes[dtype])
            pos += 8 + numel * sizes[dtype]
        import os
        self._file_size = os.path.getsize(path)
        self._consumed = pos

    def state_dict(self):
        return PthWeights.state_dict(self)

    def read_storage(self, key):
        pos, length = self._offsets[key]
        self._file.seek(pos)
        return self._file.read(length)

    def tensor_numpy(self, ref):
        return PthWeights.tensor_numpy(self, ref)


def open_pth(path):
    with open(path, "rb") as f:
        magic = f.read(2)
    if magic == b"PK":
        return PthWeights(path)
    return LegacyPthWeights(path)
