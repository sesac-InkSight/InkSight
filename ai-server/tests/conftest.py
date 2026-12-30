"""시험은 app.main을 import하면서 앱을 만든다. 실제 회사를 부르지 않게 가짜 LLM을 명시한다."""
import os

os.environ.setdefault("AI_PROVIDER", "fake")
