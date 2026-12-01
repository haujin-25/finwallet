#!/bin/sh
set -eu
umask 077

generate() {
    service=$1
    password=$2
    key="/keys/$service/server.p12"
    if [ ! -s "$key" ]; then
        workspace=$(mktemp -d "/keys/$service/.generate.XXXXXX")
        keytool -genkeypair -alias "$service" -keyalg RSA -keysize 3072 -validity 365 \
            -dname "CN=$service" -ext "SAN=dns:$service,dns:localhost,ip:127.0.0.1" \
            -storetype PKCS12 -keystore "$workspace/server.p12" -storepass "$password"
        chown 10001:10001 "$workspace/server.p12"
        mv "$workspace/server.p12" "$key"
        rmdir "$workspace"
    fi
    keytool -exportcert -rfc -alias "$service" -keystore "$key" \
        -storepass "$password" -file "/trust/$service.pem.tmp"
}

generate backend "$BACKEND_TLS_PASSWORD"
generate gateway "$GATEWAY_TLS_PASSWORD"
trust=$(mktemp -d)
for service in backend gateway; do
    keytool -importcert -noprompt -alias "$service" -file "/trust/$service.pem.tmp" \
        -keystore "$trust/local.p12" -storetype PKCS12 -storepass changeit
    chmod 644 "/trust/$service.pem.tmp"
    mv "/trust/$service.pem.tmp" "/trust/$service.pem"
done
chmod 644 "$trust/local.p12"
mv "$trust/local.p12" /trust/local.p12
rmdir "$trust"
