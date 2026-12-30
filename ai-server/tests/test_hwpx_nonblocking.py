"""결과지를 만드는 동안에도 AI 서버는 다른 요청을 받아야 한다."""
import asyncio
import io
import threading
import zipfile
from concurrent.futures import ThreadPoolExecutor

import httpx

from app import hwpx_export
from app.llm import FakeClient
from app.main import create_app


def test_other_requests_are_served_while_hwpx_is_built(monkeypatch):
    other_done = threading.Event()
    served_during_build = []

    def slow_build(_):
        served_during_build.append(other_done.wait(timeout=2))
        return b"hwpx"

    monkeypatch.setattr(hwpx_export, "build", slow_build)

    async def run():
        transport = httpx.ASGITransport(app=create_app(client=FakeClient(), token=""))
        async with httpx.AsyncClient(transport=transport, base_url="http://test") as http:
            building = asyncio.create_task(http.post("/report/hwpx", json={"info": "i"}))
            await asyncio.sleep(0.05)
            assert (await http.get("/health")).status_code == 200
            other_done.set()
            assert (await building).content == b"hwpx"

    asyncio.run(run())
    assert served_during_build == [True]


def test_concurrent_builds_do_not_break_each_other():
    """python-hwpx는 동시에 실행하면 깨진다. 여러 명이 한꺼번에 내려받아도 모두 만들어져야 한다."""
    req = hwpx_export.HwpxRequest(info="i", report="x",
                                  responses=[hwpx_export.HwpxResponse(no=i, card="I") for i in range(10)])
    with ThreadPoolExecutor(8) as pool:
        results = list(pool.map(hwpx_export.build, [req] * 24))
    assert all(zipfile.ZipFile(io.BytesIO(data)).testzip() is None for data in results)
