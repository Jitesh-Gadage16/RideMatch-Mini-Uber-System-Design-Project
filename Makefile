.PHONY: up down reset ps logs topics core gateway web simulator check

up:        ## start Postgres, Redis, Kafka, topic init, Kafka UI
	docker compose up -d

down:      ## stop containers, keep data
	docker compose down

reset:     ## stop containers AND delete the Postgres volume
	docker compose down -v

ps:
	docker compose ps

logs:
	docker compose logs -f --tail=100

topics:    ## list Kafka topics
	docker exec rm-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list

core:      ## run the Spring Boot core on :8080
	cd core && mvn spring-boot:run

gateway:   ## run the Node gateway on :4000
	cd gateway && npm run dev

web:       ## run the React app on :5173
	cd web && npm run dev

simulator: ## run the driver simulator smoke test
	cd simulator && npm run dev

check:     ## hit every health endpoint
	@curl -s localhost:8080/api/health && echo
	@curl -s localhost:4000/health && echo
