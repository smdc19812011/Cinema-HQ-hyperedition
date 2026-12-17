# Colab LLM Android

1. Open a Colab notebook on an L4/A100 GPU runtime, paste `colab/serve_llm.py` into one cell,
   set `REPO_ID` to the exact Hugging Face repo, run it. It prints a URL and API key.
2. Open this folder in Android Studio (it generates the Gradle wrapper on first sync),
   then Build > Build APK(s). Install the APK, enter the URL and key in the app.
Tunnel URL changes every Colab session. Disconnect the runtime when done to save compute units.
