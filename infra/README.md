# Infrastructure (`infra/`)

Terraform configuration for running `commerce-order-service` on AWS. It is validated in CI (`fmt -check`, `validate`) and has never been applied, so the steps under Usage are untested. It is not free to run: the Application Load Balancer and Fargate are billed.

- **Networking (`network.tf`)**: VPC (`10.20.0.0/16`), 2 public subnets, 2 private subnets, Internet Gateway, and least-privilege security groups (ALB -> ECS `8080` -> RDS `5432`).
- **Database (`database.tf`)**: Private, encrypted RDS PostgreSQL 16 (`db.t4g.micro`) with 7-day automated backups.
- **Compute & Observability (`ecs.tf`)**: ECR repository with scan-on-push, ECS Fargate cluster with Container Insights, Application Load Balancer checking `/actuator/health`, Secrets Manager for `DB_PASSWORD` and `JWT_SECRET`, and CloudWatch Logs.
- **Kafka & OTLP**: Connects to external Kafka / Redpanda Cloud via `kafka_bootstrap_servers` and exports OpenTelemetry traces via `otel_exporter_otlp_endpoint`.

## Usage

```bash
cd infra
cp terraform.tfvars.example terraform.tfvars
# Edit terraform.tfvars with your secrets and Redpanda/Kafka bootstrap servers

terraform init
terraform plan -out=tfplan
terraform apply tfplan
```

Build and push the container image to the created ECR repository:

```bash
ECR_URL=$(terraform output -raw ecr_repository_url)
docker build -t "$ECR_URL:latest" ..
docker push "$ECR_URL:latest"
```

Tear down all resources:

```bash
terraform destroy
```
