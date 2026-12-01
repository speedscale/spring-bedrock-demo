# Add a new feature to a recorded suite

The app has a new operation. `POST /api/chat/summary` turns a support conversation into a handoff for the next agent. The accepted recording in `proxymock/recordings/support-chat` covers `POST /api/chat` and `GET /actuator/health`, so the suite can pass while summaries are broken.

This guide records one real conversation, adds it to a copy of the suite and replays the copy offline. You need proxymock, Java 21, Python 3 and the built app (`./scripts/build-app.sh`). Recording calls Bedrock, so it needs AWS credentials with model access and each message is a paid call. The replays use dummy credentials and make no AWS calls.

## Run it in Kiro Crew

Open this repository as the project in a new Crew chat and keep the same chat for every prompt. Read each command and result before you send the next one.

> Run the tests we already have with proxymock and show me what they cover

The accepted suite has 10 cases and 40 assertions. Look at the operation coverage as well as the verdict. `POST /api/chat/summary` has zero requests.

> Start recording traffic for my app with proxymock.

Crew starts the app under the recorder and tells you which port to use. In your own terminal, run the chat client through that port.

```bash
./ticket-chat --port 14193
```

Describe a problem, answer the assistant's reply, then type `/summary` and `/exit`. Use made-up account details.

> Stop recording and show me what we captured.

Check the routes and statuses, and confirm each app request has a matching Bedrock reply.

> Add these requests to a copy of our suite. Try it with the existing mocks.

This run should fail. The old recording has no Bedrock reply for your conversation and passthrough is off, so the new requests return HTTP 503 where the recording has 200. The original cases still pass.

> Use the Bedrock replies from my capture. Run the full suite twice.

Both runs should pass with zero mock misses and zero passthrough calls.

> Show what changed from the original suite, including OpenAPI coverage.

## Run it by hand

These are the commands behind the prompts. The runner defaults to ports 8080 and 4140. Set the two port variables if the app is already running on 8080.

```bash
export PROXYMOCK_IT_APP_PORT=18194 PROXYMOCK_IT_PROXY_PORT=14194
./scripts/proxymock-it.sh baseline
```

Read `proxymock/results/baseline/summary.json` and `coverage-replayed.json`.

Set `AWS_PROFILE` to a profile with Bedrock access, then record. Requests sent to port 14193 are captured along with the Bedrock calls they cause.

```bash
export AWS_REGION=us-east-1 AWS_EC2_METADATA_DISABLED=true
eval "$(aws configure export-credentials --profile "$AWS_PROFILE" --format env)"
PORT=18191 SERVER_ADDRESS=127.0.0.1 proxymock record --no-cert-install \
  --out proxymock/tmp/capture \
  --dlp-config proxymock/dlprules/spring-bedrock-demo-capture.json \
  --svc-name spring-bedrock-demo --app-host 127.0.0.1 \
  --app-port 18191 --proxy-in-port 14193 --proxy-out-port 14190 \
  -- "$JAVA_HOME/bin/java" -jar target/app.jar
```

Check `http://127.0.0.1:18191/actuator/health` directly so health probes stay out of the capture. Run `./ticket-chat --port 14193` in a second terminal, then stop the recorder with Ctrl-C.

Copy the accepted suite and the capture into a new candidate. The helper refuses to overwrite an existing directory, rejects duplicate files or UUIDs, and writes each file's source and SHA-256 hash to `provenance.json`. Both inputs stay unchanged.

```bash
python3 scripts/extend-recording.py \
  proxymock/recordings/support-chat proxymock/tmp/capture proxymock/tmp/candidate
export PROXYMOCK_IT_RECORDING=proxymock/tmp/candidate
```

Replay the candidate against the original mocks, then against its own mocks twice. Each run needs a new name.

```bash
PROXYMOCK_IT_MOCK_RECORDING=proxymock/recordings/support-chat \
  ./scripts/proxymock-it.sh candidate-old-mocks
./scripts/proxymock-it.sh candidate-1
./scripts/proxymock-it.sh candidate-2
python3 scripts/proxymock-it-report.py report \
  proxymock/results/candidate-1 proxymock/results/candidate-2
```

## What to expect

A conversation with two messages and one summary adds three app requests and three Bedrock replies. In our run the candidate had 13 cases and 52 assertions. With the original mocks, the three new requests failed with three mock misses. With the captured mocks, both runs passed all 52 assertions with five Bedrock hits.

| Suite | Operations | Statuses | Fields |
|---|---|---|---|
| Accepted | 2 of 3 | 3 of 8 | 4 of 10 |
| Candidate | 3 of 3 | 4 of 8 | 5 of 10 |

Your counts depend on how long the conversation is. The failed run reports higher status coverage because its 503 responses count as exercised statuses. Take coverage from the passing runs.

## Review before you accept the candidate

- Read the captured headers and bodies for anything that should have been redacted. The capture policy redacts authorization and session-token headers.
- Confirm the original pairs have the same hashes in `provenance.json` as in `proxymock/recordings/support-chat.sha256.json`.
- Read the new expected responses. A recorded Bedrock reply is frozen so the test repeats. It says nothing about what a later model call will return, and operation coverage does not tell you the summary is accurate.
- Leave expected responses alone when a run fails. Find out whether the app or the test setup is wrong first.

`proxymock/tmp` and `proxymock/results` are ignored by Git. Commit a candidate as the accepted suite only after someone has reviewed it.
