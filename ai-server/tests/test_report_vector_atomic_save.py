"""보고서 RAG: 벡터 파일 안전 저장(_write_json_atomically) 시험.

기존 시험과 겹치지 않는 것만 본다.
- test_report_retriever.py: 두 저장 함수의 새 파일 저장 → 로딩 왕복, 잘못된 검색 벡터면 파일을 만들지 않음
- test_report_rag_fixes.py: 잘못된 전문 지식 벡터면 새 파일을 만들지 않고 기존 파일 바이트 보존, 표준 JSON
여기서 추가하는 것(두 저장 함수 모두)
1. 기존 파일을 새 내용으로 교체, 저장 형식이 실제 저장소 파일과 바이트 단위로 같음(이전 직접 쓰기 방식과도 같음)
2. 모의 실패: JSON 중간까지 쓰고 실패 / fsync 실패 / os.replace 실패
   → 예외가 그대로 올라오고, 기존 파일은 바이트·로딩 결과 보존, 새 파일은 생기지 않음, 임시 파일이 남지 않음
3. 저장 순서: 같은 폴더에 임시 파일 → 전부 쓰고 flush → fsync → 닫은 뒤 os.replace
4. 검사 실패면 임시 파일 생성·fsync·replace를 아예 시작하지 않음

범위: 정상 저장과 모의 예외만 확인한다. 실제 전원 차단·프로세스 강제 종료 시 안전성은 이 시험으로 보장하지 않는다.
모든 파일은 tmp_path 안에서만 만든다. 실제 API·네트워크는 쓰지 않는다.
"""
import json
import os
import shutil
import tempfile
from copy import deepcopy
from pathlib import Path

import pytest

import app.report_retriever as rr
from app.interpretation_rules import KNOWLEDGE_DIR
from tests.test_report_retriever import DIM, knowledge, unit

QUERY = rr.build_query_text("통제와 스트레스 내성", ["대처 방식"])


# ---- 두 저장 함수를 같은 방식으로 다루기 위한 도우미 ----

class ContextTarget:
    name = "context"
    filename = "vectors.json"

    def __init__(self):
        self.k = knowledge()

    def old(self):
        return {"K_A": unit(0), "K_B": unit(1)}

    def new(self):
        return {"K_A": [0.5] * DIM, "K_B": unit(7)}

    def invalid(self):
        return {"K_A": unit(0)}  # ID 누락

    def save(self, value, path):
        rr.save_context_vectors(self.k, value, path)

    def load(self, path):
        return rr.load_context_vectors(self.k, path)

    def payload(self, value):
        return {"schema_version": "1.0", "embedding_model": rr.EMBEDDING_MODEL, "dimension": DIM,
                "source_hash": rr.calculate_source_hash(self.k), "vectors": value}


class QueryTarget:
    name = "query"
    filename = "query.json"

    def old(self):
        return unit(3)

    def new(self):
        return [0.25] * DIM

    def invalid(self):
        return unit(0, DIM - 1)  # 차원 부족

    def save(self, value, path):
        rr.save_query_vector(QUERY, value, path)

    def load(self, path):
        return rr.load_query_vector(QUERY, path)

    def payload(self, value):
        return {"schema_version": "1.0", "embedding_model": rr.EMBEDDING_MODEL, "dimension": DIM,
                "query_text": QUERY, "vector": value}


@pytest.fixture(params=[ContextTarget, QueryTarget], ids=["context", "query"])
def target(request):
    return request.param()


def legacy_bytes(tmp_path: Path, data) -> bytes:
    """개선 전 저장 방식(대상 파일을 직접 열어 json.dump)이 만들던 바이트."""
    path = tmp_path / "legacy_format.json"
    with path.open("w", encoding="utf-8") as file:
        json.dump(data, file, ensure_ascii=False, indent=2, allow_nan=False)
    data_bytes = path.read_bytes()
    path.unlink()
    return data_bytes


def files_in(directory: Path) -> list[str]:
    return sorted(p.name for p in directory.iterdir())


class Recorder:
    """임시 파일 생성·flush·fsync·replace 순서와 그 시점의 파일 상태를 기록한다(실제 동작은 그대로 실행)."""

    def __init__(self, monkeypatch):
        self.events = []
        self.temp_files = []
        real_ntf = tempfile.NamedTemporaryFile
        real_fsync = os.fsync
        real_replace = os.replace

        def ntf(*args, **kwargs):
            self.events.append(("create", kwargs))
            f = real_ntf(*args, **kwargs)
            self.temp_files.append(f)
            real_flush = f.flush

            def flush():
                self.events.append(("flush", None))
                return real_flush()

            f.flush = flush
            return f

        def fsync(fd):
            # fsync 시점에 디스크(운영체제)에 이미 전체 JSON이 넘어가 있어야 한다
            path = Path(self.temp_files[-1].name)
            self.events.append(("fsync", path.read_bytes()))
            return real_fsync(fd)

        def replace(src, dst):
            self.events.append(("replace", (Path(src), Path(dst), [f.closed for f in self.temp_files])))
            return real_replace(src, dst)

        monkeypatch.setattr(rr.tempfile, "NamedTemporaryFile", ntf)
        monkeypatch.setattr(rr.os, "fsync", fsync)
        monkeypatch.setattr(rr.os, "replace", replace)

    def kinds(self):
        return [kind for kind, _ in self.events]

    def get(self, kind):
        return [value for k, value in self.events if k == kind]


# =====================================================================
# 1. 정상 저장: 새 파일, 기존 파일 교체, 형식 유지
# =====================================================================

def test_new_file_then_replace_existing(tmp_path, target):
    path = tmp_path / target.filename
    old, new = target.old(), target.new()
    old_copy, new_copy = deepcopy(old), deepcopy(new)
    target.save(old, path)
    assert target.load(path) == old
    target.save(new, path)
    assert target.load(path) == new
    assert path.read_bytes() == legacy_bytes(tmp_path, target.payload(new))
    assert files_in(tmp_path) == [target.filename]  # 임시 파일 없음
    assert old == old_copy and new == new_copy       # 입력 원본 보존


def test_replace_keeps_file_usable_after_many_saves(tmp_path, target):
    """같은 대상을 여러 번 교체해도 매번 마지막 내용만 남고 임시 파일이 쌓이지 않는다."""
    path = tmp_path / target.filename
    for i in range(5):
        value = target.new() if i % 2 else target.old()
        target.save(value, path)
        assert target.load(path) == value
        assert files_in(tmp_path) == [target.filename]


def lf(data: bytes) -> bytes:
    return data.replace(b"\r\n", b"\n")


def test_real_files_resaved_in_same_format(tmp_path):
    """실제 저장소 벡터 파일을 tmp에 다시 저장하면 이전 저장 방식과 바이트까지 같고,
    저장소 파일과도 줄바꿈 문자만 빼고 같다(들여쓰기·키 순서·숫자 표기·한글 그대로).
    줄바꿈은 텍스트 모드 기본값(Windows CRLF)이라 운영체제에 따라 다를 수 있어 저장소 파일과는 LF로 맞춰 비교한다."""
    k = rr.load_control_context()
    vectors = rr.load_context_vectors(k, KNOWLEDGE_DIR / "control_vectors.json")
    query_text = rr.build_control_query_text()
    query = rr.load_query_vector(query_text, KNOWLEDGE_DIR / "control_query_vector.json")
    rr.save_context_vectors(k, vectors, tmp_path / "control_vectors.json")
    rr.save_query_vector(query_text, query, tmp_path / "control_query_vector.json")
    saved_context = (tmp_path / "control_vectors.json").read_bytes()
    saved_query = (tmp_path / "control_query_vector.json").read_bytes()
    assert saved_context == legacy_bytes(tmp_path, json.loads(saved_context))
    assert saved_query == legacy_bytes(tmp_path, json.loads(saved_query))
    assert lf(saved_context) == lf((KNOWLEDGE_DIR / "control_vectors.json").read_bytes())
    assert lf(saved_query) == lf((KNOWLEDGE_DIR / "control_query_vector.json").read_bytes())
    assert "해석 영역".encode("utf-8") in (tmp_path / "control_query_vector.json").read_bytes()  # \\u 이스케이프 아님
    assert files_in(tmp_path) == ["control_query_vector.json", "control_vectors.json"]


# =====================================================================
# 2. 모의 실패: 기존 파일 보존, 새 파일 미생성, 임시 파일 정리
# =====================================================================

class DiskFull(OSError):
    pass


def fail_json_midway(monkeypatch):
    real_dumps = json.dumps

    def dump(obj, fp, **kwargs):
        text = real_dumps(obj, **kwargs)
        fp.write(text[: len(text) // 2])   # 절반만 쓰고
        fp.flush()                          # 디스크로도 넘긴 뒤
        raise DiskFull("모의: 디스크 공간 부족")

    monkeypatch.setattr(rr.json, "dump", dump)


def fail_fsync(monkeypatch):
    def fsync(fd):
        raise DiskFull("모의: fsync 실패")

    monkeypatch.setattr(rr.os, "fsync", fsync)


def fail_replace(monkeypatch):
    def replace(src, dst):
        # 실패 시점에 임시 파일은 완성돼 있다(정리 대상이 실제로 존재)
        assert Path(src).exists() and Path(src).stat().st_size > 0
        raise PermissionError("모의: 대상 파일 교체 실패")

    monkeypatch.setattr(rr.os, "replace", replace)


FAILURES = {
    "json-partial": (fail_json_midway, DiskFull, "디스크 공간 부족"),
    "fsync": (fail_fsync, DiskFull, "fsync 실패"),
    "replace": (fail_replace, PermissionError, "교체 실패"),
}


@pytest.mark.parametrize("failure", list(FAILURES))
def test_failure_keeps_existing_file(tmp_path, monkeypatch, target, failure):
    path = tmp_path / target.filename
    target.save(target.old(), path)
    before = path.read_bytes()
    install, error, message = FAILURES[failure]
    with monkeypatch.context() as m:
        install(m)
        with pytest.raises(error, match=message):
            target.save(target.new(), path)
    assert path.read_bytes() == before
    assert target.load(path) == target.old()
    assert files_in(tmp_path) == [target.filename]
    # 실패 뒤에도 같은 경로에 정상 저장할 수 있다
    target.save(target.new(), path)
    assert target.load(path) == target.new()


@pytest.mark.parametrize("failure", list(FAILURES))
def test_failure_on_new_file_leaves_nothing(tmp_path, monkeypatch, target, failure):
    path = tmp_path / target.filename
    install, error, message = FAILURES[failure]
    install(monkeypatch)
    with pytest.raises(error, match=message):
        target.save(target.new(), path)
    assert not path.exists()
    assert files_in(tmp_path) == []


def test_failure_leaves_unrelated_files_untouched(tmp_path, monkeypatch, target):
    """정리는 이번에 만든 임시 파일만 지운다(같은 폴더의 다른 파일·비슷한 이름은 그대로)."""
    others = {"other.json": b'{"x": 1}', f".{target.filename}.keep.tmp": b"keep", "notes.txt": "한글".encode("utf-8")}
    for name, data in others.items():
        (tmp_path / name).write_bytes(data)
    fail_replace(monkeypatch)
    with pytest.raises(PermissionError):
        target.save(target.new(), tmp_path / target.filename)
    assert files_in(tmp_path) == sorted(others)
    assert all((tmp_path / name).read_bytes() == data for name, data in others.items())


# =====================================================================
# 3. 저장 순서: 같은 폴더 임시 파일 → flush → fsync → 닫은 뒤 replace
# =====================================================================

def test_write_order_same_dir_flush_fsync_close_replace(tmp_path, monkeypatch, target):
    sub = tmp_path / "knowledge"
    sub.mkdir()
    path = sub / target.filename
    target.save(target.old(), path)
    rec = Recorder(monkeypatch)
    target.save(target.new(), path)

    kinds = rec.kinds()
    assert kinds[0] == "create" and kinds[-1] == "replace"
    assert kinds.index("flush") < kinds.index("fsync") < kinds.index("replace")
    assert kinds.count("create") == kinds.count("fsync") == kinds.count("replace") == 1

    create_kwargs = rec.get("create")[0]
    assert Path(create_kwargs["dir"]) == sub
    assert create_kwargs["delete"] is False

    src, dst, closed = rec.get("replace")[0]
    assert dst == path
    assert src.parent == path.parent and src != path           # 같은 폴더의 다른 파일
    assert src.name.startswith(".") and src.suffix == ".tmp"    # 숨김 임시 파일 이름
    assert closed == [True]                                     # 닫힌 뒤 교체

    # fsync 시점에 이미 완전한 JSON이 쓰여 있었다(flush가 fsync보다 먼저)
    synced = rec.get("fsync")[0]
    assert synced == path.read_bytes()
    assert json.loads(synced.decode("utf-8")) == target.payload(target.new())

    assert not src.exists()
    assert files_in(sub) == [target.filename]


def test_temp_file_not_created_in_cwd_or_system_temp(tmp_path, monkeypatch, target):
    """작업 폴더나 시스템 임시 폴더가 아니라 대상 폴더에만 임시 파일을 만든다."""
    work = tmp_path / "cwd"
    work.mkdir()
    sys_tmp = tmp_path / "systemp"
    sys_tmp.mkdir()
    dest = tmp_path / "dest"
    dest.mkdir()
    monkeypatch.chdir(work)
    monkeypatch.setattr(tempfile, "tempdir", str(sys_tmp))
    seen = []
    real_replace = os.replace

    def replace(src, dst):
        seen.append(Path(src).parent)
        return real_replace(src, dst)

    monkeypatch.setattr(rr.os, "replace", replace)
    target.save(target.new(), dest / target.filename)
    assert seen == [dest]
    assert files_in(work) == [] and files_in(sys_tmp) == []


# =====================================================================
# 4. 검사 실패면 저장 작업을 시작하지 않는다
# =====================================================================

def forbid_file_operations(monkeypatch):
    def forbidden(name):
        def call(*args, **kwargs):
            raise AssertionError(f"검사 실패인데 {name} 호출")
        return call

    monkeypatch.setattr(rr.tempfile, "NamedTemporaryFile", forbidden("NamedTemporaryFile"))
    monkeypatch.setattr(rr.os, "fsync", forbidden("fsync"))
    monkeypatch.setattr(rr.os, "replace", forbidden("replace"))
    monkeypatch.setattr(rr, "_write_json_atomically", forbidden("_write_json_atomically"))


def test_invalid_input_starts_no_file_operation(tmp_path, monkeypatch, target):
    path = tmp_path / target.filename
    target.save(target.old(), path)
    before = path.read_bytes()
    forbid_file_operations(monkeypatch)
    with pytest.raises(ValueError):
        target.save(target.invalid(), path)
    assert path.read_bytes() == before
    assert files_in(tmp_path) == [target.filename]


def test_blank_query_text_starts_no_file_operation(tmp_path, monkeypatch):
    forbid_file_operations(monkeypatch)
    with pytest.raises(ValueError, match="검색 문장이 비어"):
        rr.save_query_vector("  ", unit(0), tmp_path / "query.json")
    assert files_in(tmp_path) == []


def test_missing_target_directory_fails_without_side_effects(tmp_path, target):
    """대상 폴더가 없으면 임시 파일도 만들 수 없어 실패하고, 아무것도 생기지 않는다."""
    missing = tmp_path / "no_such_dir" / target.filename
    with pytest.raises(FileNotFoundError):
        target.save(target.new(), missing)
    assert files_in(tmp_path) == []
