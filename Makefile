.PHONY: demo demo-down

# Order during a broker outage, then the Jaeger trace and the trial balance. Needs Docker and python3.
demo:
	docker compose up -d --build postgres redpanda jaeger app
	python3 scripts/demo.py

demo-down:
	docker compose down -v
