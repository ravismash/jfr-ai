# Example: an old JDBC driver in a tool pins virtual threads

The reproduction behind the README example. You need PostgreSQL, Ollama with `llama3.1:8b`, and JDK 21
(JDK 24+ doesn't pin in `synchronized`). Install jfr-ai first: `mvn install -DskipTests` in the repo root.

```
# Ollama answering 4 requests at once, so tool calls overlap
OLLAMA_NUM_PARALLEL=4 ollama serve

./run.sh $JAVA21_HOME 42.5.6 2 old     # pgjdbc with synchronized around socket I/O
./run.sh $JAVA21_HOME 42.7.4 2 new     # pgjdbc with ReentrantLock
```

Each run sends 24 requests, 8 at a time (`REQ`, `CONC`), on 2 carrier threads, prints p50/p95, and then runs
`JfrAiReport` on the recording in `out/`. `PGUSER`, `PGPASSWORD` and `JDBC` set the database connection,
`-DbaseUrl` the model endpoint (default `http://localhost:11434/v1`). The tool's query is `pg_sleep(0.3)`
(`-DquerySec`), a stand-in for a slow query.
