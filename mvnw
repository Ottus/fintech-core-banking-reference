#!/usr/bin/env sh
set -eu

MAVEN_VERSION="3.9.9"
MAVEN_URL="https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/${MAVEN_VERSION}/apache-maven-${MAVEN_VERSION}-bin.zip"
WRAPPER_BASE="${HOME}/.m2/wrapper/dists/apache-maven-${MAVEN_VERSION}"
MAVEN_HOME="${WRAPPER_BASE}/apache-maven-${MAVEN_VERSION}"
MAVEN_CMD="${MAVEN_HOME}/bin/mvn"

if [ -n "${JAVA_HOME:-}" ] && [ -x "${JAVA_HOME}/bin/java" ]; then
    JAVA_CMD="${JAVA_HOME}/bin/java"
else
    JAVA_CMD="$(command -v java || true)"
fi

if [ -z "${JAVA_CMD}" ]; then
    echo "[ERROR] Java 25 LTS was not found on PATH or JAVA_HOME." >&2
    exit 1
fi

JAVA_VER="$("${JAVA_CMD}" -version 2>&1 | head -n 1)"
case "${JAVA_VER}" in
    *'version "25.'*|*'version "25"'*) ;;
    *)
        echo "[ERROR] Java 25 LTS is required, but found: ${JAVA_VER}" >&2
        exit 1
        ;;
esac

if [ ! -x "${MAVEN_CMD}" ]; then
    echo "[mvnw] Bootstrapping Apache Maven ${MAVEN_VERSION} into ${WRAPPER_BASE} ..."
    mkdir -p "${WRAPPER_BASE}"
    ZIP_FILE="${WRAPPER_BASE}/maven.zip"
    if command -v curl >/dev/null 2>&1; then
        curl -fsSL "${MAVEN_URL}" -o "${ZIP_FILE}"
    elif command -v wget >/dev/null 2>&1; then
        wget -qO "${ZIP_FILE}" "${MAVEN_URL}"
    else
        echo "[ERROR] Neither curl nor wget is available to download Maven." >&2
        exit 1
    fi
    unzip -q -o "${ZIP_FILE}" -d "${WRAPPER_BASE}"
    rm -f "${ZIP_FILE}"
    chmod +x "${MAVEN_CMD}"
fi

exec "${MAVEN_CMD}" "$@"
