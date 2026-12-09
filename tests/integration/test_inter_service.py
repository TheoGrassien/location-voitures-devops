"""Tests boîte noire du graphe complet (TP 03), contre les conteneurs Compose démarrés.

    docker compose up --build --detach --wait
    python3 tests/integration/test_inter_service.py -v

Seule la bibliothèque standard est utilisée : le test n'a besoin que de Python et
traverse les vraies frontières entre services (HTTP vers cars, AMQP vers notifications).
"""

from __future__ import annotations

import json
import os
import time
import unittest
from datetime import date, timedelta
from decimal import Decimal
from urllib.error import HTTPError
from urllib.request import Request, urlopen

CARS_URL = os.environ.get("CARS_URL", "http://localhost:8080")
RESERVATIONS_URL = os.environ.get("RESERVATIONS_URL", "http://localhost:8081")
NOTIFICATIONS_URL = os.environ.get("NOTIFICATIONS_URL", "http://localhost:8082")


def call(method: str, url: str, body: dict | None = None) -> tuple[int, dict | list]:
    data = json.dumps(body).encode() if body is not None else None
    request = Request(url, data=data, method=method, headers={"Content-Type": "application/json"})
    try:
        with urlopen(request, timeout=10) as response:
            return response.status, json.load(response)
    except HTTPError as error:
        payload = error.read()
        return error.code, json.loads(payload) if payload else {}


def reservation_for(car_id: int, *, start_in_days: int = 30, days: int = 3) -> dict:
    start = date.today() + timedelta(days=start_in_days)
    return {
        "carId": car_id,
        "customerName": "Alice Martin",
        "startDate": start.isoformat(),
        "endDate": (start + timedelta(days=days)).isoformat(),
    }


def wait_for_notification(reservation_id: int, event_type: str, timeout: float = 20) -> dict:
    """Les notifications sont asynchrones : on attend que l'événement soit consommé."""
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        _, notifications = call("GET", f"{NOTIFICATIONS_URL}/api/notifications")
        for notification in notifications:
            if (
                notification["reservationId"] == reservation_id
                and notification["eventType"] == event_type
            ):
                return notification
        time.sleep(0.5)
    raise AssertionError(f"Aucune notification {event_type} pour la réservation {reservation_id}")


class InterServiceTest(unittest.TestCase):
    def available_car(self) -> dict:
        status, cars = call("GET", f"{CARS_URL}/api/cars?available=true")
        self.assertEqual(status, 200)
        self.assertTrue(cars, "aucune voiture disponible dans cars")
        return cars[0]

    def test_reservation_lifecycle_crosses_all_services(self) -> None:
        car = self.available_car()

        # reservations -> cars (REST) : prix lu dans cars, voiture marquée louée
        status, reservation = call(
            "POST", f"{RESERVATIONS_URL}/api/reservations", reservation_for(car["id"], days=3)
        )
        self.assertEqual(status, 201, reservation)
        self.assertEqual(reservation["status"], "CONFIRMED")
        self.assertEqual(reservation["days"], 3)
        self.assertEqual(
            Decimal(str(reservation["totalPrice"])), Decimal(str(car["pricePerDay"])) * 3
        )
        _, rented = call("GET", f"{CARS_URL}/api/cars/{car['id']}")
        self.assertFalse(rented["available"])

        # reservations -> RabbitMQ -> notifications (événement reservation.created)
        created = wait_for_notification(reservation["id"], "reservation.created")
        self.assertEqual(created["recipient"], "Alice Martin")

        # Une voiture louée ne peut pas être réservée une seconde fois
        status, problem = call(
            "POST", f"{RESERVATIONS_URL}/api/reservations", reservation_for(car["id"])
        )
        self.assertEqual(status, 409, problem)

        # Annulation : la voiture redevient disponible et le client est prévenu
        status, cancelled = call(
            "POST", f"{RESERVATIONS_URL}/api/reservations/{reservation['id']}/cancel"
        )
        self.assertEqual(status, 200, cancelled)
        self.assertEqual(cancelled["status"], "CANCELLED")
        _, returned = call("GET", f"{CARS_URL}/api/cars/{car['id']}")
        self.assertTrue(returned["available"])
        wait_for_notification(reservation["id"], "reservation.cancelled")

    def test_unknown_car_is_rejected_with_422(self) -> None:
        status, problem = call(
            "POST", f"{RESERVATIONS_URL}/api/reservations", reservation_for(999_999)
        )
        self.assertEqual(status, 422, problem)

    def test_invalid_period_is_rejected_with_400(self) -> None:
        body = reservation_for(self.available_car()["id"])
        body["endDate"] = body["startDate"]
        status, problem = call("POST", f"{RESERVATIONS_URL}/api/reservations", body)
        self.assertEqual(status, 400, problem)


if __name__ == "__main__":
    unittest.main()
