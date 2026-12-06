#!/usr/bin/env python3
"""Static checks for SwiftDrop Kubernetes manifests. Does not print secret values."""

from __future__ import annotations

import re
import subprocess
import sys
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[1]
K8S = ROOT / "k8s"
TAG = (K8S / "IMAGE_TAG").read_text().strip()
ERRORS: list[str] = []

APP_IMAGES = {
    "api-gateway": f"swiftdrop/api-gateway:{TAG}",
    "auth-service": f"swiftdrop/auth-service:{TAG}",
    "parcel-service": f"swiftdrop/parcel-service:{TAG}",
    "pricing-service": f"swiftdrop/pricing-service:{TAG}",
    "merchant-service": f"swiftdrop/merchant-service:{TAG}",
    "dispatch-service": f"swiftdrop/dispatch-service:{TAG}",
    "courier-service": f"swiftdrop/courier-service:{TAG}",
    "tracking-service": f"swiftdrop/tracking-service:{TAG}",
    "notification-service": f"swiftdrop/notification-service:{TAG}",
    "reporting-service": f"swiftdrop/reporting-service:{TAG}",
    "frontend": f"swiftdrop/frontend:{TAG}",
}
JAVA_PORTS = {
    "api-gateway": 8080,
    "auth-service": 8081,
    "parcel-service": 8082,
    "pricing-service": 8083,
    "merchant-service": 8084,
    "dispatch-service": 8085,
    "courier-service": 8086,
    "tracking-service": 8087,
    "notification-service": 8088,
    "reporting-service": 8090,
}
WITH_DB = {
    "auth-service",
    "parcel-service",
    "pricing-service",
    "merchant-service",
    "dispatch-service",
    "courier-service",
    "tracking-service",
    "notification-service",
}


def fail(message: str) -> None:
    ERRORS.append(message)


def load_docs(path: Path) -> list[dict]:
    docs = list(yaml.safe_load_all(path.read_text()))
    return [doc for doc in docs if isinstance(doc, dict)]


def kustomize(path: Path) -> list[dict]:
    result = subprocess.run(
        ["kubectl", "kustomize", str(path)],
        check=False,
        capture_output=True,
        text=True,
    )
    if result.returncode != 0:
        fail(f"kubectl kustomize {path} failed: {result.stderr.strip()}")
        return []
    docs = list(yaml.safe_load_all(result.stdout))
    return [doc for doc in docs if isinstance(doc, dict)]


def secret_example_keys() -> set[str]:
    keys: set[str] = set()
    for doc in load_docs(K8S / "secrets.example.yaml"):
        if doc.get("kind") == "Secret":
            keys.update((doc.get("stringData") or {}).keys())
    return keys


def check_rendered(docs: list[dict], cloud: bool) -> None:
    example_keys = secret_example_keys()
    deployments = [doc for doc in docs if doc.get("kind") == "Deployment"]
    names = {doc["metadata"]["name"] for doc in deployments}
    expected = set(APP_IMAGES) | {"rabbitmq"}
    if names != expected:
        fail(f"deployment set mismatch: extra={names - expected} missing={expected - names}")

    token_workloads = set()
    gateway_token_workloads = set()
    cloudinary_workloads = set()
    referenced_secret_keys: set[str] = set()

    for doc in docs:
        kind = doc.get("kind")
        meta_name = doc.get("metadata", {}).get("name")
        if kind == "Secret":
            fail(f"rendered manifest contains Secret {meta_name}")
        if kind == "Service":
            service_type = doc.get("spec", {}).get("type", "ClusterIP")
            if service_type not in ("ClusterIP", None):
                fail(f"service {meta_name} is {service_type}")
        if kind == "Ingress":
            for rule in doc.get("spec", {}).get("rules") or []:
                for path in (rule.get("http") or {}).get("paths") or []:
                    backend = path["backend"]["service"]["name"]
                    if backend not in ("frontend", "api-gateway"):
                        fail(f"ingress {meta_name} routes to {backend}")
        if kind == "PersistentVolumeClaim" and meta_name == "rabbitmq-data":
            spec = doc["spec"]
            if spec.get("storageClassName") != "local-path":
                fail("rabbitmq-data storage class is not local-path")
            if "ReadWriteOnce" not in spec.get("accessModes", []):
                fail("rabbitmq-data is not ReadWriteOnce")

    for doc in deployments:
        name = doc["metadata"]["name"]
        pod = doc["spec"]["template"]["spec"]
        if pod.get("automountServiceAccountToken") is not False:
            fail(f"{name} mounts a service account token")
        if pod.get("serviceAccountName") != "swiftdrop-workload":
            fail(f"{name} does not use swiftdrop-workload")
        pod_security = pod.get("securityContext") or {}
        if pod_security.get("runAsNonRoot") is not True:
            fail(f"{name} is not runAsNonRoot")
        if (pod_security.get("seccompProfile") or {}).get("type") != "RuntimeDefault":
            fail(f"{name} does not set RuntimeDefault seccomp")
        containers = pod.get("containers") or []
        if len(containers) != 1:
            fail(f"{name} should have one container")
            continue
        container = containers[0]
        security = container.get("securityContext") or {}
        if security.get("allowPrivilegeEscalation") is not False:
            fail(f"{name} allows privilege escalation")
        if "ALL" not in (security.get("capabilities") or {}).get("drop", []):
            fail(f"{name} does not drop all capabilities")
        resources = container.get("resources") or {}
        for section in ("requests", "limits"):
            values = resources.get(section) or {}
            if "cpu" not in values or "memory" not in values:
                fail(f"{name} is missing {section} cpu or memory")
        image = container.get("image", "")
        pull = container.get("imagePullPolicy")
        if ":latest" in image:
            fail(f"{name} uses the latest tag")
        if cloud:
            if pull != "Always":
                fail(f"cloud {name} pull policy is {pull}")
            if name in APP_IMAGES and not image.startswith("registry.example.invalid/"):
                fail(f"cloud {name} image is not the placeholder registry: {image}")
            if not pod.get("imagePullSecrets"):
                fail(f"cloud {name} has no imagePullSecrets")
        else:
            if pull != "IfNotPresent":
                fail(f"{name} pull policy is {pull}")
            if name in APP_IMAGES and image != APP_IMAGES[name]:
                fail(f"{name} image is {image}, expected {APP_IMAGES[name]}")
        if name == "rabbitmq":
            if image != "rabbitmq:3.13-management-alpine":
                fail(f"unexpected rabbitmq image {image}")
            if security.get("readOnlyRootFilesystem") is True:
                fail("rabbitmq root filesystem should stay writable")
            mounts = {item["mountPath"] for item in container.get("volumeMounts") or []}
            if "/var/lib/rabbitmq" not in mounts:
                fail("rabbitmq data volume is not mounted")
            for probe_name in ("startupProbe", "readinessProbe", "livenessProbe"):
                command = ((container.get(probe_name) or {}).get("exec") or {}).get("command") or []
                if "rabbitmq-diagnostics" not in command:
                    fail(f"rabbitmq {probe_name} is not rabbitmq-diagnostics")
            continue

        if security.get("readOnlyRootFilesystem") is not True:
            fail(f"{name} root filesystem is writable")
        probes = {
            "startupProbe": container.get("startupProbe") or {},
            "readinessProbe": container.get("readinessProbe") or {},
            "livenessProbe": container.get("livenessProbe") or {},
        }
        for probe_name, probe in probes.items():
            http_get = probe.get("httpGet") or {}
            if not http_get:
                fail(f"{name} {probe_name} is not an HTTP probe")
                continue
            path = http_get.get("path")
            if name == "frontend":
                if path != "/healthz":
                    fail(f"frontend {probe_name} path is {path}")
            elif probe_name == "readinessProbe":
                if path != "/actuator/health/readiness":
                    fail(f"{name} readiness path is {path}")
            elif path != "/actuator/health/liveness":
                fail(f"{name} {probe_name} path is {path}")
        port = (container.get("ports") or [{}])[0].get("containerPort")
        if name == "frontend":
            if port != 8080:
                fail(f"frontend container port is {port}")
        elif port != JAVA_PORTS[name]:
            fail(f"{name} container port is {port}")
        env_names = [item.get("name") for item in container.get("env") or []]
        if "DISPATCH_SERVICE_TOKEN" in env_names:
            token_workloads.add(name)
        if "GATEWAY_SERVICE_TOKEN" in env_names:
            gateway_token_workloads.add(name)
        if any(item and item.startswith("CLOUDINARY_") for item in env_names):
            cloudinary_workloads.add(name)
        for item in container.get("env") or []:
            secret_ref = (item.get("valueFrom") or {}).get("secretKeyRef") or {}
            key = secret_ref.get("key")
            if key:
                referenced_secret_keys.add(key)
                if key not in example_keys:
                    fail(f"{name} references secret key {key} missing from secrets.example.yaml")

    if token_workloads != {"dispatch-service", "courier-service"}:
        fail(f"DISPATCH_SERVICE_TOKEN workloads are {sorted(token_workloads)}")
    if gateway_token_workloads != {"api-gateway", "auth-service"}:
        fail(f"GATEWAY_SERVICE_TOKEN workloads are {sorted(gateway_token_workloads)}")
    if cloudinary_workloads != {"parcel-service"}:
        fail(f"Cloudinary workloads are {sorted(cloudinary_workloads)}")

    services = {doc["metadata"]["name"]: doc for doc in docs if doc.get("kind") == "Service"}
    for name, port in JAVA_PORTS.items():
        service_port = services[name]["spec"]["ports"][0]
        if service_port.get("port") != port or service_port.get("targetPort") not in (port, "http"):
            fail(f"{name} service port does not match container port {port}")
    frontend_port = services["frontend"]["spec"]["ports"][0]
    if frontend_port.get("port") != 80 or frontend_port.get("targetPort") not in (8080, "http"):
        fail("frontend service does not target container port 8080")
    rabbit_ports = [item.get("port") for item in services["rabbitmq"]["spec"]["ports"]]
    if rabbit_ports != [5672]:
        fail(f"rabbitmq service ports are {rabbit_ports}")

    if not any(doc.get("kind") == "ServiceAccount" and doc["metadata"]["name"] == "swiftdrop-workload" for doc in docs):
        fail("swiftdrop-workload ServiceAccount is missing")


def check_sources() -> None:
    # Request headers are copied by GatewayProxyController through ForwardedRequestHeaders.
    gateway = "\n".join(
        (ROOT / "api-gateway/src/main/java/com/swiftdrop/gateway/controller" / name).read_text()
        for name in ("GatewayProxyController.java", "ForwardedRequestHeaders.java")
        if (ROOT / "api-gateway/src/main/java/com/swiftdrop/gateway/controller" / name).exists())
    if "X-Dispatch-Service-Token" not in gateway or "headers.remove(\"X-Dispatch-Service-Token\")" not in gateway:
        fail("API Gateway does not strip X-Dispatch-Service-Token")
    kustomization = (K8S / "kustomization.yaml").read_text()
    if "secrets.example.yaml" in kustomization:
        fail("secrets.example.yaml is included in the default kustomization")
    nested = K8S / "overlays/cloud/kustomization.yaml"
    if nested.exists() and "../../" in nested.read_text():
        fail("k8s/overlays/cloud still references the parent kustomization and creates a cycle")
    compose = (ROOT / "docker-compose.yml").read_text()
    # Image tags may be overridable (`swiftdrop/x:${SWIFTDROP_IMAGE_TAG:-1.0.0}`); the default must match the manifests.
    compose = re.sub(r"\$\{[A-Z0-9_]+:-([^}]+)\}", r"\1", compose)
    for image in APP_IMAGES.values():
        if f"image: {image}" not in compose:
            fail(f"docker-compose.yml does not set {image}")
    if ":-guest" in compose:
        fail("docker-compose.yml still falls back to the guest RabbitMQ credential")
    frontend_tag = ROOT.parent / "swiftdrop-frontend" / "IMAGE_TAG"
    if frontend_tag.exists() and frontend_tag.read_text().strip() != TAG:
        fail("frontend IMAGE_TAG does not match k8s/IMAGE_TAG")
    frontend_nginx = ROOT.parent / "swiftdrop-frontend" / "nginx.conf"
    if frontend_nginx.exists():
        nginx = frontend_nginx.read_text()
        if "listen 8080;" not in nginx or "location = /healthz" not in nginx:
            fail("frontend nginx is not listening on 8080 with /healthz")
        if "localhost:8083" in (ROOT.parent / "swiftdrop-frontend").joinpath("src/services/pricing.service.ts").read_text():
            fail("frontend pricing client still calls localhost:8083")
    for dockerfile in ROOT.glob("services/*/Dockerfile"):
        text = dockerfile.read_text()
        if "eclipse-temurin:21-" not in text or "USER 1000:1000" not in text:
            fail(f"{dockerfile} is not a Java 21 non-root image")
    gateway_docker = (ROOT / "api-gateway/Dockerfile").read_text()
    if "eclipse-temurin:21-" not in gateway_docker or "USER 1000:1000" not in gateway_docker:
        fail("api-gateway Dockerfile is not a Java 21 non-root image")
    for name in WITH_DB:
        properties = (ROOT / f"services/{name}/src/main/resources/application.properties").read_text()
        if "management.endpoint.health.group.liveness.include=livenessState" not in properties:
            fail(f"{name} liveness group is not limited to livenessState")
        if "readinessState,db" not in properties:
            fail(f"{name} readiness group does not include the database")
        if "show-details=always" in properties:
            fail(f"{name} exposes actuator health details")
    reporting = (ROOT / "services/reporting-service/src/main/resources/application.properties").read_text()
    gateway_props = (ROOT / "api-gateway/src/main/resources/application.properties").read_text()
    for label, text in (("reporting-service", reporting), ("api-gateway", gateway_props)):
        if "show-details=never" not in text or "group.readiness.include=readinessState" not in text:
            fail(f"{label} probe health groups are incomplete")
        if "readinessState,db" in text:
            fail(f"{label} readiness depends on a database it does not have")
    guard = None
    for name in WITH_DB:
        properties = (ROOT / f"services/{name}/src/main/resources/application.properties").read_text()
        if "spring.flyway.enabled=${SWIFTDROP_DB_MIGRATE:false}" not in properties:
            fail(f"{name} can still migrate during ordinary startup")
        if "spring.flyway.enabled=true" in properties:
            fail(f"{name} enables Flyway unconditionally")
        if "spring.jpa.hibernate.ddl-auto=validate" not in properties:
            fail(f"{name} does not validate its schema")
        if "ddl-auto=update" in properties or "ddl-auto=none" in properties:
            fail(f"{name} can change or ignore its schema on startup")
        source = ROOT / f"services/{name}/src/main/java/com/swiftdrop/db/SharedDatabaseMigrationGuard.java"
        imports = ROOT / f"services/{name}/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports"
        if not source.exists() or "Ordinary startup does not migrate" not in source.read_text():
            fail(f"{name} is missing the shared-database migration guard")
        if not imports.exists() or "com.swiftdrop.db.SharedDatabaseMigrationGuard" not in imports.read_text():
            fail(f"{name} does not register the migration guard")
        text = source.read_text()
        if guard is None:
            guard = text
        elif text != guard:
            fail(f"{name} migration guard does not match the other services")
        manifest = (K8S / "services" / f"{name}.yaml").read_text()
        if 'name: SWIFTDROP_DB_MIGRATE' not in manifest or 'value: "false"' not in manifest:
            fail(f"{name} deployment does not force SWIFTDROP_DB_MIGRATE=false")
        if "SWIFTDROP_MIGRATION_MODE" in manifest:
            fail(f"{name} deployment sets a migration mode")
    if "network-policies" in (K8S / "kustomization.yaml").read_text():
        fail("default kustomization applies NetworkPolicies before live selectors are known")
    compose = (ROOT / "docker-compose.yml").read_text()
    if "wget" in compose:
        fail("docker-compose.yml still uses wget")
    if compose.count('"-cp", "/opt/http-probe", "HttpProbe"') != 10:
        fail("Java Compose health checks do not use the image HttpProbe")
    if 'curl", "-fsS"' not in compose:
        fail("frontend Compose health check does not use curl")
    if 'rabbitmq-diagnostics", "-q", "check_port_connectivity"' not in compose:
        fail("RabbitMQ Compose health check is not rabbitmq-diagnostics")
    for dockerfile in list(ROOT.glob("services/*/Dockerfile")) + [ROOT / "api-gateway/Dockerfile"]:
        if "/opt/http-probe" not in dockerfile.read_text():
            fail(f"{dockerfile} does not build HttpProbe")


def main() -> int:
    check_sources()
    local_docs = kustomize(K8S)
    cloud_docs = kustomize(ROOT / "deploy/cloud")
    if not local_docs or not cloud_docs:
        if ERRORS:
            print(f"{len(ERRORS)} Kubernetes validation error(s):", file=sys.stderr)
            for message in ERRORS:
                print(f"- {message}", file=sys.stderr)
        return 1
    check_rendered(local_docs, cloud=False)
    check_rendered(cloud_docs, cloud=True)
    if ERRORS:
        print(f"{len(ERRORS)} Kubernetes validation error(s):", file=sys.stderr)
        for message in ERRORS:
            print(f"- {message}", file=sys.stderr)
        return 1
    print(f"Kubernetes manifests match image tag {TAG}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
