# Spring Bedrock Demo

A Java 21 Spring Boot API and terminal chat for troubleshooting support issues with Amazon Bedrock Converse. Forked from [AWS's Spring AI Bedrock sample](https://github.com/aws-samples/sample-springai-amazonbedrock). The server has one cloud dependency and no database.

## Contents

- [Prerequisites](#prerequisites)
- [Run locally](#run-locally)
- [Architecture](#architecture)
- [Recorded-traffic integration tests](#recorded-traffic-integration-tests)
- [Maintain an existing suite in Kiro Crew](#maintain-an-existing-suite-in-kiro-crew)
- [Generate demo traffic in Kubernetes](#generate-demo-traffic-in-kubernetes)
- [API contract and CI](#api-contract-and-ci)
- [Kubernetes](#kubernetes)
- [License](#license)

## Prerequisites

| Task | Requirements |
| --- | --- |
| Run the app and chat | JDK 21, AWS credentials with Bedrock access, Python 3 (chat client), curl. AWS CLI v2 if you use `AWS_PROFILE`. |
| Recorded-traffic tests | Java 21, Python 3, curl, lsof, proxymock. No AWS access needed. |
| Kubernetes demo traffic | kubectl pointed at your demo cluster, with the app deployed. |

## Run locally

Install JDK 21 and configure AWS credentials with access to Bedrock. The application uses the AWS SDK default credential chain. When `AWS_PROFILE` is set, the launcher uses AWS CLI v2 and Python 3 to export that profile's current credentials into the JVM environment without writing them to disk.

```bash
export AWS_PROFILE=your-profile
./scripts/build-app.sh
./scripts/run-app.sh
```

Set `JAVA_HOME` to your JDK 21 installation. The API listens on port 8080. Override `PORT`, `AWS_REGION`, or `BEDROCK_MODEL_ID` as needed. The defaults are `us-east-1` and `us.anthropic.claude-sonnet-5-5`; the model must be available in your account. Each successful chat request makes a paid Bedrock call.

```bash
curl --fail http://localhost:8080/api/chat \
  -H 'Content-Type: application/json' \
  -d '{"prompt":"How do I reset my password?"}'
./scripts/smoke-test.sh
```

### Talk to the support assistant

With the server running, open a terminal in this repository and run:

```bash
./ticket-chat
```

Type your question at `You>`. Tell the assistant what happened when you tried its advice. Type `/summary` to turn the exchange into a handoff for a support agent. You can keep talking, start over with `/new`, or leave with `/exit`. The Python 3 client keeps up to 20 completed exchanges in memory and sends them with follow-ups. Each message and summary uses the server's configured Bedrock model. Use `./ticket-chat --port PORT_NUMBER` if the server listens on a different port.

`POST /api/chat` returns `{"response":"..."}`. `POST /api/chat/summary` returns `{"summary":"..."}`. Both accept a nonblank `prompt` of up to 4000 characters. For a conversation, send `turns: []` on the first request and include previous `{"user":"...","assistant":"..."}` exchanges in order on subsequent requests. The API stores no session state. Invalid requests return HTTP 400. Bedrock failures, empty responses, and replies cut off at the model's token limit return HTTP 503 with `{"error":"..."}`. A method other than POST returns HTTP 405 and a non-JSON `Content-Type` returns HTTP 415, both with the same `{"error":"..."}` body.

## Architecture

Example deployment and demo workflow. The S3 collector follows the [documented BYOC installation](https://docs.speedscale.com/byoc/configure-kubernetes/#amazon-s3-with-eks-iam-roles-for-service-accounts) in namespace `byoc-s3`. IRSA, capture and storage settings belong in a private overlay.

### Application architecture

![API traffic generator, Kubernetes Service and Spring Boot API in EKS calling Bedrock Sonnet 5.5 and STS](docs/architecture/application.svg)

### Capture and storage

![Speedscale capture routed through Kubernetes namespaces to S3 and Speedscale Cloud](docs/architecture/capture-storage.svg)

### Local testing in Kiro

![Pull an S3 snapshot into Kiro, mock AWS calls, replay tests, and check assertions and OpenAPI schema coverage](docs/architecture/local-testing.svg)

[Mermaid sources and rendering instructions](docs/architecture/README.md).

## Recorded-traffic integration tests

See the [finished report](docs/testing/report.md). Review the [approved spec](.kiro/specs/recorded-traffic-integration-tests/spec.md) and [redacted recording](proxymock/recordings/support-chat/README.md). The suite starts this app locally with recorded Bedrock responses, compares every recorded API response, evaluates native assertions and measures native OpenAPI coverage. Local replay needs no AWS access and makes no paid model calls. STS is unused with dummy local credentials.

Install proxymock, Java 21, Python 3, curl and lsof. Set `JAVA21_HOME` to your JDK 21 directory if it is not the Homebrew installation. From the repository root, use a new name for each run:

```bash
./scripts/proxymock-it.sh run-1
./scripts/proxymock-it.sh run-2
python3 scripts/proxymock-it-report.py report proxymock/results/run-1 proxymock/results/run-2
```

Evidence is saved separately under `proxymock/results/<run-name>/`. Keep the inputs unchanged between runs. The accepted recording covers the original endpoints. It has gaps for the documented 503 responses and the ticket-summary operation. The fixtures, DLP policy and reusable test assets belong in Git; generated results and caches are ignored. Raw captures and private deployment settings stay outside this repository.

The saved suite was validated twice with Java 21 and released proxymock `v2.5.1322`. It uses the built-in `regression` test configuration and launches the Java binary directly under the proxymock wrapper.

## Maintain an existing suite in Kiro Crew

Follow the [suite-maintenance guide](docs/testing/suite-maintenance.md) to record the new ticket-summary operation and its Bedrock response, add both to the accepted suite, and compare OpenAPI coverage.

## Generate demo traffic in Kubernetes

With the app deployed and kubectl pointed at your demo cluster, run the [API client Job](k8s/api-client/job.yaml). It calls the Kubernetes Service at `http://spring-bedrock-demo.spring-bedrock-demo.svc.cluster.local:8080`, so captured requests use the Service hostname.

```bash
job=$(kubectl create -f k8s/api-client/job.yaml -o name)
kubectl -n spring-bedrock-demo logs -f "$job" --pod-running-timeout=120s
kubectl -n spring-bedrock-demo wait --for=condition=complete "$job" --timeout=480s
```

Each run creates a new Job: 30 sequential requests, two seconds apart, with at most 16 paid Bedrock calls. It mixes valid prompts, rejected blank prompts and health checks, stops on an unexpected status or connection error, and never retries. Logs include the UTC capture window and `X-Demo-Run` marker. Jobs expire after one hour. Keep capture and snapshot configuration private.

## API contract and CI

The checked-in contract is [openapi.yaml](src/main/resources/static/openapi.yaml), served at [http://localhost:8080/openapi.yaml](http://localhost:8080/openapi.yaml). It documents requests, response fields, validation errors, dependency failures, and application health. Review contract changes with application changes; use a pinned revision when measuring schema coverage.

`./mvnw verify` runs the HTTP integration tests with a test-only replacement for the model. No AWS credentials or cloud calls are needed in CI. The runtime always uses Bedrock. GitHub Actions also validates the OpenAPI document, renders the Kubernetes overlay, and builds the container. Deployment is manual.

## Kubernetes

The reusable [Kubernetes base](k8s/base) provides one replica, a ClusterIP service, resource limits, a non-root container, and health probes. Supply your image and a `bedrock-credentials` Secret from a private deployment overlay. The application supports standard AWS environment credentials; cluster-specific credentials, capture configuration, storage settings, and endpoints belong outside this public repository.

Health checks do not call Bedrock. The API has no authentication or public ingress. Use the API client Job for demo traffic; port-forwarding is available for local debugging. The shared Speedscale skills and MCP settings belong in Kiro user configuration. This repository contains the application-specific spec, test runner and redacted traffic assets.

## License

[MIT-0](LICENSE), retaining the upstream AWS license.
