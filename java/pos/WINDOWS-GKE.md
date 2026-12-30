# Capture a Windows checkout and replay it in GKE

Check that two failed lookups leave the customer’s total at **$14.04**. Record one checkout with the Java Agent. Then run the same Swing panel headlessly in GKE. Robot Framework presses the buttons and checks the basket. The Speedscale responder supplies the recorded API replies.

```mermaid
flowchart LR
  subgraph Windows
    POS[Register + Java Agent] --> APIs[Catalog + Inventory]
  end
  subgraph GKE
    LB[Private TCP 4222] --> N[netdissect] --> F[Forwarder]
    R[Robot] --> S[Swing register] --> M[Responder]
  end
  POS -->|copy| LB
  F --> C[Speedscale Cloud]
  C -->|actions via script| R
  C -->|replies via operator| M
```

Use **synthetic data only**. The agent sends plain NATS over a private route. Anyone who can reach the listener can publish. Use an isolated lab, restrict ingress and check the route before capture. Stop if the lab requires encrypted or authenticated publishing.

## What you need

Clone [speedscale/demo](https://github.com/speedscale/demo) on the Windows desktop and the operator workstation. Run the scripts from `java/pos`. In VS Code open [Checkout.code-workspace](Checkout.code-workspace) and select **Terminal → Run Task**. The same Python scripts work in other editors. Use Python 3.10 or later and a JDK 17 with `java`, `javac` and `jar` on PATH. On Windows use `python` for the examples that use `python3`.

- **Windows desktop** with ports 8091 and 8092 free, a dedicated private source address and a private route to GKE. The tested route used a Windows Server 2025 VM with no public IP in the same VPC and region as GKE.
- **Operator workstation** with an approved Speedscale Cloud tenant, a configured `speedctl` client for that tenant, and `kubectl` with an explicit lab context. Keep credentials outside the repository. Only the workstation needs those credentials.
- **Platform team** with a dedicated GKE Standard lab, Helm, permission to create an internal load balancer, and a Speedscale operator connected to the same tenant. The workstation creates a namespace, a ConfigMap, a Deployment and a TrafficReplay and uses pod exec. The cluster needs access to the Speedscale images and services, Docker Hub and PyPI. The demo uses one private GKE 1.36 node, Java Agent v0.1.118 and operator chart 2.5.1677. Autopilot and Agent Sandbox require separate validation.

## 1. Prepare the private listener

If a working private collector is available, go to step 2. For a new lab, use a cluster with [GKE subsetting and internal load balancer support](https://docs.cloud.google.com/kubernetes-engine/docs/concepts/service-load-balancer-parameters). The template needs GKE 1.33.1-gke.1779000 or later with subsetting enabled. Keep the internal load balancer class in the template.

For a new operator installation, provision the `speedscale` namespace and the `speedscale-apikey` Secret through your approved secret manager. Set `SPEEDSCALE_APP_URL` to the tenant hostname and `SPEEDSCALE_API_KEY` to the operator key. Set `CTX` to the lab kubeconfig context, `APP_HOST` to the same hostname without a scheme, and `CLUSTER` to the Forwarder's cluster name. Use a unique name for this lab.

```bash
helm install speedscale speedscale-operator --repo https://speedscale.github.io/operator-helm/ \
  --kube-context "${CTX:?}" --namespace speedscale --version 2.5.1677 \
  --set apiKeySecret=speedscale-apikey --set appUrl="${APP_HOST:?}" \
  --set clusterName="${CLUSTER:?}" --set createJKS=false --set-string deployDemo= \
  -f gke/java-only-values.yaml --wait --timeout 5m
```

The Java-only values disable eBPF capture. Leave shared installations unchanged. Check that the `speedscale-nettap` DaemonSet has a ready `speedscale-netdissect` container with label `app=speedscale-nettap` on the pod and NATS on port 42427.

```bash
kubectl --context "${CTX:?}" -n speedscale describe daemonset speedscale-nettap
```

Run **Render private GKE service** or set `WINDOWS_IP` to the dedicated Windows source as seen by GKE after routing. The script writes a manifest locally. Inspect its single /32 source and internal class. Creating this Service incurs load balancer charges.

```bash
python3 scripts/service.py --source "${WINDOWS_IP:?}"
kubectl --context "${CTX:?}" create -f build/private-service.yaml
kubectl --context "${CTX:?}" -n speedscale get endpointslice -l kubernetes.io/service-name=checkout-agent-private
kubectl --context "${CTX:?}" -n speedscale get service checkout-agent-private
```

Wait for the endpoint on 42427 and an address in the EXTERNAL-IP column. Confirm in Google Cloud that the forwarding rule is **INTERNAL**, TCP 4222. Check effective firewall rules, including any broader VPC rules, pod access and NodePorts. Confirm the Windows machine can reach TCP 4222 and a different private client cannot. Give Windows the load balancer address. It can change if you recreate the Service.

## 2. Capture on Windows

Obtain the Java Agent from the release image. A platform engineer can run this on a Docker workstation and transfer just the JAR to `java/pos/build/nettap-agent.jar` on Windows.

```bash
mkdir -p build
image=gcr.io/speedscale/nettap:v0.1.118
docker pull --platform linux/amd64 "$image"
cid=$(docker create --platform linux/amd64 "$image")
docker cp "$cid:/usr/local/share/nettap-agent.jar" build/nettap-agent.jar
docker rm "$cid"
```

Run **Capture checkout**. Supply the private load balancer address and the Forwarder cluster name. The script verifies the JAR checksum, starts both loopback APIs and attaches the agent to the register. The host aliases apply only to that JVM. The desktop needs no Kubernetes credentials or port forwarding.

For a headless rehearsal, use PowerShell and add `--smoke`. Omit that flag to open the register.

```powershell
$vip = Read-Host 'Private load balancer IPv4'
$cluster = Read-Host 'Forwarder cluster name'
python scripts/capture.py --address $vip --cluster $cluster --smoke
```

Save the unique service name printed by the script. Wait for the NATS connection. For a manual capture, click only the following buttons and wait three seconds between clicks.

1. Select **Tape measure**, **Driver bits**, then **Work gloves**.
2. Select **Complete checkout**. Expect $46.93 before tax and $50.80 after tax.
3. Select **Start next order**.
4. Enter `TAPE-01`, `LAMP-01`, then `UNKNOWN`. Select **Add item** once per code. The last two lookups must leave $14.04 in the basket.
5. Wait six seconds and close the register. The script stops both APIs.

## 3. Create the Cloud snapshot

On the workstation, wait for the unique service and final request to appear in Cloud. Within 15 minutes of starting capture, run **Create checkout snapshot**. Supply the absolute config path, Speedscale context, Forwarder cluster name and the service from step 2. The script uses the capture namespace `checkout`. This is a traffic label.

```bash
python3 scripts/snapshot.py --config "${CONFIG:?}" --context "${SPEEDSCALE_CONTEXT:?}" \
  --cluster "${CLUSTER:?}" --service "${SERVICE:?}"
```

Use the downloaded snapshot directory named by UUID as `SNAPSHOT_DIR`. Keep it outside the clone. Expect eight actions, eleven reactions and zero rejected records. If Cloud rejects the clicks, check the agent version. A new capture should show `swing.invalid:80`. This port is recording metadata. The private listener stays on 4222.

## 4. Replay and check the result

Run **Replay checkout** on the workstation. Supply the snapshot directory and the lab kubeconfig context. The script validates the recording before it creates resources. To inspect the Robot suite locally first, use `--export-only`.

```bash
python3 scripts/replay.py --snapshot-dir "${SNAPSHOT_DIR:?}" --export-only
python3 scripts/replay.py --snapshot-dir "${SNAPSHOT_DIR:?}" --kube-context "${CTX:?}"
```

The exporter orders the accepted button actions by sequence. The [fixture](scripts/checkout.py) supplies the typed codes and expected results. Use this task for the eight-click fixture. For a single completed sale from a longer session, use the tasks below.

Each replay creates a new `pos-replay-*` namespace. The operator uses responder-only mode and host aliases for both APIs. Robot runs inside the register pod. It checks both hostnames, the basket after each click and the response IDs against the snapshot. Look for one passing test and open `report.html` or `log.html` in the printed output directory. A failed test can leave resources for inspection.

### Replay a sale selected in Speedscale Cloud

For a longer capture, select one register in the Traffic Viewer. Zoom from the first item in an empty basket through **Complete checkout**. Include the Swing clicks and all catalog and inventory calls. Exclude the previous order, the next reset and other sessions. Save that time range as a snapshot. Use the same dev or evaluation account to pull it. Skip the fixed 19-record capture task in step 3 for this path.

```bash
speedctl --config "${CONFIG:?}" --context "${SPEEDSCALE_CONTEXT:?}" pull snapshot "${SNAPSHOT_ID:?}"
```

1. Run **Record selected sale baseline** on the working version of the register. Supply the pulled UUID directory and the lab context. The exporter groups requests between consecutive clicks by capture sequence and reads each product code from the catalog path. It supports this demo’s single-item scans, shortcuts and final checkout. The operator serves the recorded replies from the same snapshot.
2. Review the original subtotal, total and status after every click in the printed `baseline.json`. Check the outcome against the original sale. Keep that file and the snapshot unchanged.
3. Run **Compare selected sale** on the changed build with that same directory, context and baseline file. Robot stops on the first difference. Check the Robot log and the response IDs in the teardown. Run the comparison again after fixing the code. On a small cluster, remove each completed replay namespace before starting the next one. Keep the local baseline file.

The script generates the Robot test locally. The Swing events identify buttons. They do not contain typed product codes or the expected screen state. Only select sales that start with an empty basket and use the default quantity. The script cannot infer missing actions before the selected time window.

## 5. Remove only the lab resources

Save the output and stop capture. For each replay, set `NS` to the exact namespace printed by the script. Check the context and namespace before deleting anything.

```bash
kubectl --context "${CTX:?}" -n "${NS:?}" get trafficreplay,pods
kubectl --context "${CTX:?}" -n "${NS:?}" delete trafficreplay checkout-mocks --ignore-not-found
kubectl --context "${CTX:?}" delete namespace "${NS:?}"
```

If you created the private Service in step 1, remove it with `kubectl --context "${CTX:?}" -n speedscale delete service checkout-agent-private`. Verify GKE removes the associated forwarding rule, backend, health check and firewall rules. Retire the dedicated lab infrastructure and demo Secret through the platform team's normal process. Keep any shared operator and cluster in place.
