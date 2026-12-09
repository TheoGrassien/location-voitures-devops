#!/usr/bin/env python3
"""Commandes locales portables qui reproduisent les portes de la CI.

    python3 scripts/devops.py verify        # tests + qualité + politique supply chain
    python3 scripts/devops.py compose-test  # graphe Compose, scénarios nominal et dégradé

Chaque commande s'arrête au premier échec et retourne le code 1.
Sous Windows, remplacer python3 par python : le script choisit mvnw.cmd tout seul.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import time
from collections.abc import Callable
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[1]
SERVICES = ("cars", "reservations", "notifications")
WORKFLOWS = ROOT / ".github" / "workflows"
COMPOSE_FILE = ROOT / "docker-compose.yml"

CARS_URL = os.environ.get("CARS_URL", "http://localhost:8080")
RESERVATIONS_URL = os.environ.get("RESERVATIONS_URL", "http://localhost:8081")
NOTIFICATIONS_URL = os.environ.get("NOTIFICATIONS_URL", "http://localhost:8082")

ACTION_SHA = re.compile(r"^[0-9a-f]{40}$")
IMAGE_DIGEST = re.compile(r"@sha256:[0-9a-f]{64}\b")


def run(command: list[str], *, cwd: Path = ROOT) -> None:
    print(f"+ {' '.join(command)}  (dans {cwd.relative_to(ROOT) or '.'})", flush=True)
    subprocess.run(command, cwd=cwd, check=True)


def maven(service: str, *goals: str) -> None:
    wrapper = ["cmd", "/c", "mvnw.cmd"] if os.name == "nt" else ["./mvnw"]
    run([*wrapper, "-B", "--no-transfer-progress", *goals], cwd=ROOT / "services" / service)


# --- Tests et qualité (TP 01) -------------------------------------------------


def test() -> None:
    for service in SERVICES:
        maven(service, "clean", "test")


def lint_java() -> None:
    for service in SERVICES:
        maven(service, "checkstyle:check")


def lint_python() -> None:
    require_module("ruff", "pip install -r requirements-dev.txt")
    run([sys.executable, "-m", "ruff", "check", "."])
    run([sys.executable, "-m", "ruff", "format", "--check", "."])


def lint() -> None:
    lint_java()
    lint_python()


# --- Politique de chaîne logicielle (TP 02) ----------------------------------


def supply_chain_policy() -> None:
    """Échoue si une action GitHub ou une image de base n'est pas immuable."""
    errors: list[str] = []

    workflows = sorted([*WORKFLOWS.glob("*.yml"), *WORKFLOWS.glob("*.yaml")])
    for workflow, number, line in numbered_lines(workflows):
        stripped = line.strip().removeprefix("- ")
        if not stripped.startswith("uses:"):
            continue
        reference = stripped.removeprefix("uses:").split("#", maxsplit=1)[0].strip()
        reference = reference.strip("'\"")
        if reference.startswith("./"):  # workflow ou action locale, versionné avec le dépôt
            continue
        if "@" not in reference or not ACTION_SHA.fullmatch(reference.rsplit("@", 1)[1]):
            errors.append(f"{workflow}:{number}: action non épinglée par SHA : {reference}")

    dockerfiles = sorted((ROOT / "services").glob("*/Dockerfile"))
    for dockerfile, number, line in numbered_lines(dockerfiles):
        if line.strip().upper().startswith("FROM ") and not IMAGE_DIGEST.search(line):
            errors.append(f"{dockerfile}:{number}: image de base sans digest : {line.strip()}")

    # Images lancées par Compose et conteneurs de service des workflows
    for path, number, line in numbered_lines([COMPOSE_FILE, *workflows]):
        stripped = line.strip()
        if not stripped.startswith("image:"):
            continue
        value = stripped.removeprefix("image:").strip()
        # Une clé sans valeur ou une expression ${{ }} ne désigne pas une image tierce
        if value and "${{" not in value and not IMAGE_DIGEST.search(value):
            errors.append(f"{path}:{number}: image sans digest : {stripped}")

    if errors:
        raise RuntimeError("Politique supply chain non respectée :\n" + "\n".join(errors))
    print("OK politique supply chain : actions épinglées par SHA, images par digest")


def numbered_lines(paths: list[Path]):
    for path in paths:
        text = path.read_text(encoding="utf-8")
        for number, line in enumerate(text.splitlines(), start=1):
            yield path.relative_to(ROOT), number, line


def verify() -> None:
    test()
    lint()
    supply_chain_policy()


# --- Environnement Compose et tests boîte noire (TP 03) ----------------------


def compose(*arguments: str) -> None:
    require_command("docker")
    run(["docker", "compose", *arguments])


def compose_up() -> None:
    compose("up", "--build", "--detach", "--wait")


def compose_down() -> None:
    compose("down", "--volumes", "--remove-orphans")


def wait_for(url: str, *, timeout_seconds: int = 90) -> None:
    deadline = time.monotonic() + timeout_seconds
    last_error: Exception | None = None
    while time.monotonic() < deadline:
        try:
            with urlopen(url, timeout=3) as response:
                if 200 <= response.status < 300:
                    print(f"OK {url}")
                    return
        # Un service peut accepter la connexion TCP avant que Spring soit prêt :
        # toute erreur réseau est considérée comme transitoire jusqu'au délai.
        except OSError as error:
            last_error = error
        time.sleep(1)
    raise RuntimeError(f"Service indisponible à {url} : {last_error}")


def smoke() -> None:
    for base_url in (CARS_URL, RESERVATIONS_URL, NOTIFICATIONS_URL):
        wait_for(f"{base_url}/actuator/health/readiness")
    with urlopen(f"{CARS_URL}/api/cars", timeout=5) as response:
        cars = json.load(response)
    if not cars:
        raise RuntimeError("Le catalogue de cars est vide")
    print(f"OK {len(cars)} voitures au catalogue")


def integration() -> None:
    smoke()
    run([sys.executable, "tests/integration/test_inter_service.py", "-v"])


def degraded() -> None:
    """À lancer avec cars arrêté : reservations doit répondre 503 sans rien enregistrer."""
    before = get_json(f"{RESERVATIONS_URL}/api/reservations")
    body = json.dumps(
        {
            "carId": 1,
            "customerName": "Test Dégradé",
            "startDate": "2099-01-10",
            "endDate": "2099-01-12",
        }
    ).encode()
    request = Request(
        f"{RESERVATIONS_URL}/api/reservations",
        data=body,
        method="POST",
        headers={"Content-Type": "application/json"},
    )
    started = time.monotonic()
    try:
        # cars.connect-timeout (2 s) + cars.read-timeout (5 s) bornent l'attente
        urlopen(request, timeout=10)
    except HTTPError as error:
        elapsed = time.monotonic() - started
        if error.code != 503:
            raise RuntimeError(f"HTTP 503 attendu, HTTP {error.code} reçu") from error
        print(f"OK cars indisponible : HTTP 503 en {elapsed:.1f} s")
    except URLError as error:
        raise RuntimeError(f"Service reservations injoignable : {error}") from error
    else:
        raise RuntimeError("HTTP 503 attendu alors que cars est arrêté")

    after = get_json(f"{RESERVATIONS_URL}/api/reservations")
    if len(after) != len(before):
        raise RuntimeError("Une réservation a été enregistrée malgré l'échec de cars")
    print("OK aucune réservation enregistrée pendant la panne")


def compose_test() -> None:
    try:
        compose_up()
        integration()
        compose("stop", "cars")
        degraded()
    finally:
        compose_down()


def get_json(url: str):
    with urlopen(url, timeout=5) as response:
        return json.load(response)


# --- Prérequis ---------------------------------------------------------------


def require_command(command: str) -> None:
    if shutil.which(command) is None:
        raise RuntimeError(f"Commande introuvable : {command}")


def require_module(module: str, hint: str) -> None:
    probe = subprocess.run(
        [sys.executable, "-c", f"import {module}"], capture_output=True, check=False
    )
    if probe.returncode != 0:
        raise RuntimeError(f"Module Python {module} absent. Installer avec : {hint}")


def prerequisites() -> None:
    checks = {
        "Python": sys.executable,
        "Java": shutil.which("java"),
        "Docker": shutil.which("docker"),
    }
    for name, location in checks.items():
        print(f"{'OK' if location else 'ABSENT'} {name}: {location or ''}")
    if not all(checks.values()):
        raise RuntimeError("Un ou plusieurs prérequis manquent")


COMMANDS: dict[str, Callable[[], None]] = {
    "prerequisites": prerequisites,
    "test": test,
    "lint": lint,
    "lint-java": lint_java,
    "lint-python": lint_python,
    "supply-chain-policy": supply_chain_policy,
    "verify": verify,
    "compose-up": compose_up,
    "compose-down": compose_down,
    "smoke": smoke,
    "integration": integration,
    "degraded": degraded,
    "compose-test": compose_test,
}


def main() -> int:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument("command", choices=COMMANDS)
    args = parser.parse_args()
    try:
        COMMANDS[args.command]()
    except (OSError, RuntimeError, subprocess.CalledProcessError) as error:
        print(f"ERREUR : {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
