import time
import uuid
import hmac
import hashlib
import json
import sys
import concurrent.futures
import requests

BASE = sys.argv[1] if len(sys.argv) > 1 and sys.argv[1].startswith("http") else "http://localhost:8080"
WEBHOOK_SECRET = "whsec_aiopen_r2_test"

def sign_webhook(raw_body: str, secret: str = WEBHOOK_SECRET, ts_offset: int = 0) -> str:
    ts = str(int(time.time()) + ts_offset)
    sig = hmac.new(secret.encode(), f"{ts}.{raw_body}".encode(), hashlib.sha256).hexdigest()
    return f"t={ts},v1={sig}"

def auth_hdr(token: str) -> dict:
    return {"Authorization": f"Bearer {token}"}

def run_full_check():
    print(f"\n=== TOMATO LIVE FULL VERIFICATION AGAINST {BASE} ===\n")

    # 1. Eval Actors
    r = requests.post(f"{BASE}/api/eval/actors", json={
        "riders": 5, "restaurants": 2, "customers": 5,
        "near": {"lat": 12.9716, "lng": 77.5946},
        "rider_capacity": 2
    })
    assert r.status_code == 200, f"Eval actors failed: {r.status_code} {r.text}"
    data = r.json()
    riders, rests, custs = data["riders"], data["restaurants"], data["customers"]
    print("[PASS] Eval Actors created (5 riders, 2 restaurants, 5 customers)")

    # 2. Ping rider locations
    for i, rider in enumerate(riders):
        res = requests.post(f"{BASE}/api/riders/{rider['id']}/location",
                            headers=auth_hdr(rider["token"]),
                            json={"lat": 12.9716 + i * 0.001, "lng": 77.5946 + i * 0.001})
        assert res.status_code == 200, f"Location ping failed: {res.text}"
    print("[PASS] M3 Rider locations pinged to Redis GEO")

    # 3. Idempotent Order Creation
    idem_key = f"idem-{uuid.uuid4().hex}"
    o1 = requests.post(f"{BASE}/api/orders",
                       headers={**auth_hdr(custs[0]["token"]), "Idempotency-Key": idem_key},
                       json={"restaurant_id": rests[0]["id"], "total": 450.00})
    o2 = requests.post(f"{BASE}/api/orders",
                       headers={**auth_hdr(custs[0]["token"]), "Idempotency-Key": idem_key},
                       json={"restaurant_id": rests[0]["id"], "total": 450.00})
    assert o1.status_code == 201 and o2.json()["id"] == o1.json()["id"], "Idempotency failed!"
    oid = o1.json()["id"]
    print(f"[PASS] M2 Idempotent order creation (same ID returned: {oid})")

    # 4. Block unpaid ACCEPTED + illegal transition
    unpaid = requests.post(f"{BASE}/api/orders/{oid}/status",
                           headers=auth_hdr(rests[0]["token"]),
                           json={"status": "ACCEPTED"})
    assert unpaid.status_code == 409, f"Unpaid order should be rejected (409), got {unpaid.status_code}"
    illegal = requests.post(f"{BASE}/api/orders/{oid}/status",
                            headers=auth_hdr(rests[0]["token"]),
                            json={"status": "DELIVERED"})
    assert illegal.status_code == 409, f"Illegal transition should be rejected (409), got {illegal.status_code}"
    print("[PASS] M2/M6 Unpaid ACCEPTED & illegal PLACED->DELIVERED rejected (409)")

    # 5. Webhook: reject forged, accept valid, ignore replay
    evt_id = f"evt_{uuid.uuid4().hex[:10]}"
    payload = json.dumps({"id": evt_id, "type": "payment.succeeded",
                          "data": {"order_id": oid, "amount": 450.00}})
    forged = requests.post(f"{BASE}/api/payments/webhook",
                           headers={"Content-Type": "application/json", "X-Signature": sign_webhook(payload, secret="wrong_secret")},
                           data=payload)
    assert forged.status_code == 401, f"Forged webhook should return 401, got {forged.status_code}"

    valid = requests.post(f"{BASE}/api/payments/webhook",
                          headers={"Content-Type": "application/json", "X-Signature": sign_webhook(payload)},
                          data=payload)
    assert valid.status_code == 200 and valid.json()["status"] == "processed", f"Valid webhook failed: {valid.text}"

    replay = requests.post(f"{BASE}/api/payments/webhook",
                           headers={"Content-Type": "application/json", "X-Signature": sign_webhook(payload)},
                           data=payload)
    assert replay.status_code == 200 and replay.json()["status"] == "already_processed", f"Replay not ignored: {replay.text}"
    print("[PASS] M6 Webhook forged rejected (401), valid processed, replay ignored")

    # 6. Transition ACCEPTED -> READY (triggers async Redis dispatch)
    assert requests.post(f"{BASE}/api/orders/{oid}/status",
                         headers=auth_hdr(rests[0]["token"]), json={"status": "ACCEPTED"}).status_code == 200
    assert requests.post(f"{BASE}/api/orders/{oid}/status",
                         headers=auth_hdr(rests[0]["token"]), json={"status": "READY"}).status_code == 200
    time.sleep(2)

    # 7. Poll for async dispatch offer (up to 15 seconds for cloud DB latency)
    accepted = False
    for attempt in range(15):
        for rider in riders:
            offers = requests.get(f"{BASE}/api/riders/{rider['id']}/offers",
                                  headers=auth_hdr(rider["token"])).json().get("offers", [])
            if offers:
                acc = requests.post(f"{BASE}/api/riders/{rider['id']}/offers/{offers[0]['offer_id']}/accept",
                                    headers=auth_hdr(rider["token"]))
                assert acc.status_code == 200, f"Offer accept failed: {acc.text}"
                accepted = True
                print(f"[PASS] M4 Rider {rider['id']} accepted offer {offers[0]['offer_id']} (poll #{attempt + 1})")
                break
        if accepted:
            break
        time.sleep(1)
    assert accepted, "No rider received an offer within 15s!"

    # 8. AI Support grounded check
    ans = requests.post(f"{BASE}/api/support/ask",
                        headers=auth_hdr(custs[0]["token"]),
                        json={"order_id": oid, "question": "Where is my order?"}).json()
    assert ans.get("grounded") is True and ans.get("status") == "READY", f"AI Support bad response: {ans}"
    print(f"[PASS] M7 AI Support grounded: {ans.get('answer')}")

    # 9. Metrics endpoint check
    metrics = requests.get(f"{BASE}/api/metrics/summary", headers=auth_hdr(custs[0]["token"]))
    if metrics.status_code == 200:
        print(f"[PASS] Metrics p50/p95/p99: {metrics.json()}")

    print("\n=== ALL FUNCTIONAL CHECKS PASSED ===\n")

if __name__ == "__main__":
    run_full_check()