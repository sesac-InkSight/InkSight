"""검사 데이터를 zip 하나로 백업하고 되살린다. 백엔드를 끄고 실행한다.

    python3 scripts/backup.py                        # backups/ 에 백업
    python3 scripts/backup.py restore backups/파일.zip  # 되살리기

backend/data 전체와, MySQL을 쓰면(local·mysql 프로필) DB 덤프를 담는다.
암호화 키(INKSIGHT_CRYPTO_KEY)는 담지 않는다. 키를 잃으면 백업도 읽을 수 없으니 따로 보관한다.
"""
import argparse
import hashlib
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import zipfile
from datetime import datetime
from pathlib import Path


class Failed(Exception):
    pass


def settings(root):
    """dev.sh처럼 루트 .env의 빈 값이 아닌 줄이 셸 환경 변수를 덮는다."""
    env = dict(os.environ)
    path = root / ".env"
    if path.is_file():
        for line in path.read_text(encoding="utf-8-sig").splitlines():
            name, eq, value = line.partition("=")
            if eq and value and not name.startswith("#"):
                env[name.strip()] = value
    return env


def profile(env):
    name = env.get("SPRING_PROFILES_ACTIVE") or "h2"
    if name not in ("h2", "local", "mysql"):
        raise Failed(f"SPRING_PROFILES_ACTIVE={name}은 지원하지 않습니다(h2, local, mysql).")
    if name != "h2" and env.get("SPRING_DATASOURCE_URL"):
        raise Failed("SPRING_DATASOURCE_URL로 접속하는 DB는 지원하지 않습니다. 그 DB는 따로 백업해 주세요.")
    return name


def key_id(env):
    """키가 같은지만 비교할 수 있는 짧은 지문. 키 자체는 담지 않는다."""
    key = env.get("INKSIGHT_CRYPTO_KEY")
    return hashlib.sha256(key.encode()).hexdigest()[:12] if key else "dev"


def mysql(env, program, *args, **io):
    port = (env.get("DB_PORT") or "3306") if profile(env) == "local" else "3306"
    cmd = [program, "--host=127.0.0.1", f"--port={port}", f"--user={env.get('DB_USERNAME') or 'inksight'}", *args]
    try:
        # 비밀번호는 명령줄에 두면 다른 프로세스가 볼 수 있어 환경 변수로 넘긴다
        subprocess.run(cmd, env={**env, "MYSQL_PWD": env.get("DB_PASSWORD", "")}, check=True, **io)
    except FileNotFoundError:
        raise Failed(f"{program}을 찾지 못했습니다. MySQL의 bin 폴더를 PATH에 넣어 주세요.") from None
    except subprocess.CalledProcessError:
        raise Failed(f"{program}이 실패했습니다. 위 메시지를 확인해 주세요.") from None


def server_running():
    try:
        with socket.create_connection(("localhost", 8080), timeout=1):
            return True
    except OSError:
        return False


def check_stopped():
    if server_running():
        raise Failed("백엔드(8080)가 켜져 있습니다. 끄고 다시 실행해 주세요. 켠 채로 복사하면 파일이 깨질 수 있습니다.")


def backup(root):
    check_stopped()
    env = settings(root)
    kind = profile(env)
    data = root / "backend" / "data"
    if kind == "h2" and not data.is_dir():
        raise Failed("backend/data가 없어 백업할 것이 없습니다.")
    folder = root / "backups"
    folder.mkdir(exist_ok=True)
    target = folder / f"inksight-{datetime.now():%Y%m%d-%H%M%S-%f}.zip"
    part = target.with_suffix(".part")  # 만들다 실패한 파일을 백업으로 착각하지 않게
    try:
        # 내담자 이름은 암호화돼 있지 않으므로 본인만 읽게 만든다
        with open(part, "xb", opener=lambda p, f: os.open(p, f, 0o600)) as out, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr("manifest.json", json.dumps({"profile": kind, "key": key_id(env)}))
            for file in sorted(data.rglob("*")):
                if file.is_file():
                    z.write(file, f"data/{file.relative_to(data).as_posix()}")
            if kind != "h2":
                with tempfile.TemporaryFile() as dump:
                    mysql(env, "mysqldump", "--no-tablespaces", "--add-drop-database",
                          # GTID 구문은 되살릴 때 관리자 권한이 필요하다. masking 정책은 MySQL 9 이후에만 있어 loose로 끈다
                          "--set-gtid-purged=OFF", "--loose-skip-masking-policies", "--databases", "inksight", stdout=dump)
                    # 중간에 끊긴 덤프로 되살리면 DB가 반만 남으므로 끝 표시를 확인한다
                    dump.seek(max(0, dump.seek(0, os.SEEK_END) - 200))
                    if b"-- Dump completed" not in dump.read():
                        raise Failed("DB 덤프가 끝까지 만들어지지 않았습니다. 위 메시지를 확인해 주세요.")
                    dump.seek(0)
                    with z.open("mysql.sql", "w", force_zip64=True) as entry:
                        shutil.copyfileobj(dump, entry)
        part.rename(target)
    finally:
        part.unlink(missing_ok=True)
    return target


def restore(root, source, force=False):
    check_stopped()
    env = settings(root)
    kind = profile(env)
    with zipfile.ZipFile(source) as z:
        if "manifest.json" not in z.namelist():
            raise Failed("InkSight 백업 파일이 아닙니다.")
        if z.testzip():
            raise Failed("백업 파일이 손상됐습니다.")
        manifest = json.loads(z.read("manifest.json"))
        if manifest["profile"] != kind:
            raise Failed(f"{manifest['profile']} 프로필의 백업인데 지금은 {kind}입니다. SPRING_PROFILES_ACTIVE를 맞춰 주세요.")
        if manifest["key"] != key_id(env) and not force:
            raise Failed("백업할 때와 암호화 키(INKSIGHT_CRYPTO_KEY)가 다릅니다. 그때의 키를 넣어 주세요(무시하려면 --force).")

        data = root / "backend" / "data"
        if data.is_dir() or kind != "h2":
            try:
                print(f"지금 상태를 먼저 백업했습니다: {backup(root)}")
            except Failed as e:
                if not force:
                    raise Failed(f"지금 상태를 백업하지 못해 멈췄습니다({e}) 그래도 되살리려면 --force") from None

        data.parent.mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(dir=data.parent) as tmp:
            z.extractall(tmp)
            new = Path(tmp) / "data"
            new.mkdir(exist_ok=True)
            if kind != "h2":
                with open(Path(tmp) / "mysql.sql", "rb") as dump:
                    mysql(env, "mysql", stdin=dump)
            if data.exists():
                data.rename(data.with_name(f"data.before-restore-{datetime.now():%Y%m%d-%H%M%S-%f}"))
            new.rename(data)


def main():
    parser = argparse.ArgumentParser(description="InkSight 데이터 백업·복원")
    parser.add_argument("command", nargs="?", choices=["backup", "restore"], default="backup")
    parser.add_argument("file", nargs="?", help="되살릴 백업 파일")
    parser.add_argument("--force", action="store_true", help="키가 다르거나 지금 상태를 백업하지 못해도 되살린다")
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    try:
        if args.command == "backup":
            print(f"백업했습니다: {backup(root)}")
            print("암호화 키(INKSIGHT_CRYPTO_KEY)는 담기지 않았습니다. 따로 보관해 주세요. 이 파일은 다른 디스크에도 복사해 두세요.")
        else:
            if not args.file or not Path(args.file).is_file():
                raise Failed("되살릴 백업 파일을 적어 주세요.")
            restore(root, Path(args.file), args.force)
            print("되살렸습니다. 서버를 켜서 확인한 뒤 backend/data.before-restore-* 폴더는 지워도 됩니다.")
    except (Failed, zipfile.BadZipFile) as e:
        sys.exit(f"[오류] {e}")


if __name__ == "__main__":
    main()
