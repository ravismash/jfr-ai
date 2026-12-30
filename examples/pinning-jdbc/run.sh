#!/bin/bash
# usage: run-pin.sh <JAVA_HOME> <pgjdbc version> <carriers or 'default'> <label>
set -e
JH=$1; V=$2; C=$3; L=$4
cd "$(dirname "$0")"
mvn -q compile dependency:build-classpath -Dpgjdbc=$V -Dmdep.outputFile=cp-$V.txt
CP=target/classes:$(cat cp-$V.txt)
PAR=""; [ "$C" != default ] && PAR="-Djdk.virtualThreadScheduler.parallelism=$C"
mkdir -p out
"$JH/bin/java" $PAR -Duser=${PGUSER:-$USER} -Dpassword=${PGPASSWORD:-} -Djdbc=${JDBC:-jdbc:postgresql://localhost:5432/postgres} \
  -XX:StartFlightRecording=filename=out/$L.jfr,settings=profile -cp "$CP" bench.PinBench ${REQ:-24} ${CONC:-8} 2>&1 | grep -v "SLF4J\|jfr,startup" | tee out/$L.txt
"$JH/bin/java" -cp "$CP" io.github.ravismash.jfrai.JfrAiReport out/$L.jfr ${SLOW:-1500} | tee -a out/$L.txt
