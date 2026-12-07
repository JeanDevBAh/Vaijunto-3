#!/bin/sh
set -eu
umask 077

DATA_ROOT=${1:-data-lab}
IDS="EMPRESA_A EMPRESA_B EMPRESA_C"
TMP_DIR=$(mktemp -d)
trap 'rm -rf "$TMP_DIR"' EXIT HUP INT TERM

if ! command -v openssl >/dev/null 2>&1 || ! command -v base64 >/dev/null 2>&1; then
    echo "openssl e base64 são necessários para provisionar as chaves." >&2
    exit 1
fi

for id in $IDS; do
    dir_name=$(printf '%s' "$id" | tr '[:upper:]' '[:lower:]')
    directory="$DATA_ROOT/$dir_name"
    mkdir -p "$directory"
    private_key="$directory/company-private.pk8"
    public_key="$directory/company-public.x509"

    if [ ! -f "$private_key" ] && [ -f "$public_key" ]; then
        echo "Chave privada ausente em $directory; não é possível reconstruir a identidade." >&2
        exit 1
    fi

    if [ ! -f "$private_key" ]; then
        openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:prime256v1 \
            -out "$TMP_DIR/$id.pem"
        openssl pkcs8 -topk8 -nocrypt -in "$TMP_DIR/$id.pem" -outform DER \
            -out "$TMP_DIR/$id-private.der"
        base64 -w 0 "$TMP_DIR/$id-private.der" > "$private_key"
    else
        base64 -d "$private_key" > "$TMP_DIR/$id-private.der"
    fi
    chmod 600 "$private_key"

    openssl pkey -inform DER -in "$TMP_DIR/$id-private.der" -pubout -outform DER \
        -out "$TMP_DIR/$id-public.der"
    base64 -w 0 "$TMP_DIR/$id-public.der" > "$TMP_DIR/$id-public.x509"
    if [ -f "$public_key" ]; then
        if ! cmp -s "$public_key" "$TMP_DIR/$id-public.x509"; then
            echo "A chave pública não corresponde à chave privada em $directory." >&2
            exit 1
        fi
    else
        cp "$TMP_DIR/$id-public.x509" "$public_key"
        chmod 644 "$public_key"
    fi
done

for id in $IDS; do
    dir_name=$(printf '%s' "$id" | tr '[:upper:]' '[:lower:]')
    roster="$DATA_ROOT/$dir_name/consortium-public-keys.properties"
    : > "$roster"
    for member in $IDS; do
        member_dir=$(printf '%s' "$member" | tr '[:upper:]' '[:lower:]')
        printf '%s=%s\n' "$member" "$(cat "$DATA_ROOT/$member_dir/company-public.x509")" >> "$roster"
    done
    chmod 644 "$roster"
done

echo "Chaves e roster provisionados em $DATA_ROOT. Proteja os arquivos company-private.pk8 (modo 0600)."
