# Connecting Oracle Cloud

With this set up, ASAA Cloud creates real virtual machines, networks, subnets and firewall rules in your Oracle Cloud account. Without it, compute and networking stay simulated.

**Status:** built and tested against a local stand-in for the Oracle API. It has not been run against a real Oracle account yet, so treat the first use as a trial (see [First run](#first-run)).

## What it does and does not do

| Resource | At Oracle |
|---|---|
| Virtual network | A VCN with an internet gateway, a route to it and one security group. No incoming port is open. Outgoing traffic is allowed. |
| Subnet | A subnet in that VCN |
| Firewall rule | One incoming allow rule for all machines of the network. No deny rules and no outgoing rules. |
| Virtual machine | Ubuntu 24.04 on a free Arm machine, with your SSH key and (unless switched off) a public address. Start, stop, restart and delete work. |
| Public IP address (reserved) | Not offered: it is not on Oracle's list of Always Free resources |
| Debian 13, Rocky 10 | Not offered: the adapter only uses the Ubuntu images Oracle publishes |

Safety rules in the code:

- Only one compartment is used. The tenancy root is refused.
- Everything it creates is tagged with its ASAA resource id. It never changes or deletes anything without that tag, so your other machines are left alone.
- Only Always Free machine types are possible. By default: 1 machine, 2 vCPU and 12 GB memory in total, 50 GB disk. The settings can lower these limits, not raise them above the free allowance.
- Only the organizations you list can create real resources. Everyone else keeps the simulator.

## Before you start

**Check what is still free.** Oracle's free allowance belongs to the whole account: 2 Arm OCPUs, 12 GB of Arm memory and 200 GB of disk, shared with machines you already run. ASAA Cloud cannot see machines outside its own compartment. If your existing machines use part of the allowance, lower the limits below to what is left. If they use all of it, Oracle answers that the limit is reached.

Do not upgrade the account to paid for this. While it is a free account, Oracle refuses anything beyond the allowance instead of charging for it. A free account also has at most 2 VCNs, so there is probably room for only one ASAA network next to your existing one.

Free machines exist only in your home region.

## 1. Create a compartment

Oracle console: **Identity & Security > Compartments > Create Compartment**. Name it `asaa-cloud` and use it for nothing else. Copy its OCID.

## 2. Create a separate user and group

Do not use your own administrator user.

1. Create a group `asaa-cloud-provisioner`.
2. Create a user `asaa-cloud-api` and add it to that group only. It needs no console password.

## 3. Allow only what is needed

**Identity & Security > Policies > Create Policy**, placed in the root compartment:

```
Allow group asaa-cloud-provisioner to manage virtual-network-family in compartment asaa-cloud
Allow group asaa-cloud-provisioner to manage instance-family in compartment asaa-cloud
Allow group asaa-cloud-provisioner to use volume-family in compartment asaa-cloud
Allow group asaa-cloud-provisioner to inspect compartments in compartment asaa-cloud
```

If your group is in another identity domain than Default, write it as `'DomainName'/'asaa-cloud-provisioner'`.

The last line lets it look up the availability domain. You can leave it out and set `ASAA_OCI_AVAILABILITY_DOMAIN` instead.

Recommended second barrier, enforced by Oracle itself: **Governance > Quota Policies**:

```
zero compute-core quotas in compartment asaa-cloud
zero compute-memory quotas in compartment asaa-cloud
set compute-core quota standard-a1-core-count to 2 in compartment asaa-cloud
set compute-memory quota standard-a1-memory-count to 12 in compartment asaa-cloud
set compute-core quota standard-a1-core-regional-count to 2 in compartment asaa-cloud
set compute-memory quota standard-a1-memory-regional-count to 12 in compartment asaa-cloud
```

All six lines are needed. Oracle checks a limit per availability domain and one for the whole region; without the last two lines the region limit is 0 and every machine fails with "The account's limit is reached".

## 4. Create the API key

Open the user `asaa-cloud-api` > **API keys** > **Add API key** > generate a key pair. Download the private key (Oracle shows it once) and keep the configuration preview open: it lists the user, fingerprint, tenancy and region.

Keep the key out of Git, chat and e-mail.

## 5. Set the variables in Render

Service `asaa-cloud` > **Environment**:

| Variable | Value |
|---|---|
| `ASAA_OCI_ENABLED` | `true` |
| `ASAA_OCI_REGION` | Your home region, for example `ap-hyderabad-1` |
| `ASAA_OCI_TENANCY_ID` | Tenancy OCID |
| `ASAA_OCI_USER_ID` | OCID of `asaa-cloud-api` |
| `ASAA_OCI_KEY_FINGERPRINT` | Fingerprint of the API key |
| `ASAA_OCI_PRIVATE_KEY` | The whole content of the private key file, with its BEGIN and END lines |
| `ASAA_OCI_COMPARTMENT_ID` | OCID of the `asaa-cloud` compartment |
| `ASAA_OCI_ALLOWED_ORGANIZATIONS` | Ids of the organizations that may create real resources, separated by commas. The console shows the id under **Settings**. |

Instead of `ASAA_OCI_PRIVATE_KEY` you can add the key as a Render secret file and set `ASAA_OCI_PRIVATE_KEY_FILE` to its path, for example `/etc/secrets/oci.pem`.

Optional:

| Variable | Default | Allowed |
|---|---|---|
| `ASAA_OCI_MAX_INSTANCES` | 1 | 1 to 2 |
| `ASAA_OCI_MAX_OCPUS` | 2 | 1 to 2 |
| `ASAA_OCI_MAX_MEMORY_GB` | 12 | 1 to 12 |
| `ASAA_OCI_MAX_BOOT_DISK_GB` | 50 | 50 to 100, per machine |
| `ASAA_OCI_AVAILABILITY_DOMAIN` | the first one Oracle lists | The full name, as the Oracle console shows it |
| `ASAA_OCI_SHAPE` | `VM.Standard.A1.Flex` | also `VM.Standard.E2.1.Micro` (1 vCPU and 1 GB per machine) |

If a value is missing or wrong, the application still starts and compute stays simulated. The Compute card on the overview page names the variable to fix; it never shows its value.

## First run

1. Open the overview page. The Compute card should say **Operational** with the check "Provider reachable".
2. In a listed organization, create in this order: a virtual network, a subnet, a firewall rule (tcp, ports 22 to 22, from your own address, for example `203.0.113.7/32`), and a virtual machine with your SSH public key.
3. When the machine is active, its details page shows the address: `ssh ubuntu@<address>`.
4. Check in the Oracle console that everything is in the `asaa-cloud` compartment and tagged `asaa-managed-by`.
5. Delete the machine, the rule, the subnet and the network in ASAA Cloud, and check that the compartment is empty.

## If something goes wrong

| Message | Meaning |
|---|---|
| Waiting for a free machine | Oracle has no free Arm capacity at the moment. This is common. ASAA Cloud keeps trying by itself, see [below](#waiting-for-a-free-machine). |
| No free machine (failed) | No machine became free within 24 hours. Delete the failed machine and try again later. |
| It may exist there (failed) | ASAA Cloud gave up and Oracle could not be asked whether the machine exists. Delete the entry: that removes the machine if there is one. |
| Not created: ... (failed) | The requester's role, the organization's policy or its quota changed while the machine was waiting. |
| The account's limit is reached | The free allowance or the VCN limit is used up, or the quota policy of step 3 misses its two `regional` lines. Nothing was charged. |
| Oracle did not accept the server's API key | Check the user, fingerprint, key and region |
| Oracle does not permit this | Check the policy and the compartment OCID |

A failed resource stays in the list. Deleting it also removes whatever Oracle had already created for it.

Oracle may reclaim free machines that stay idle for 7 days. ASAA Cloud does not notice that by itself yet, and still shows the machine as active.

## Waiting for a free machine

When Oracle answers "Out of host capacity", the machine stays in the list as **Waiting for a free machine** with the time of the next try.

- It is tried again about every 10 minutes (8 to 12), for at most 24 hours from the request. A longer `Retry-After` from Oracle is respected.
- "Too many requests" during the wait does not end it. Neither does a short outage at Oracle: after five quick attempts it goes back to waiting. A refusal, such as a used-up limit or a rejected key, ends it at once.
- **Cancel** stops the wait. **Delete** stops it and removes the entry; if a try is running at that moment, the removal starts up to a minute later, so that a machine created by that last try is removed too.
- The wait is stored in the database and continues after a restart. **It needs a running server:** on Render's free plan the service sleeps after 15 minutes without visitors, and nothing is tried while it sleeps. An open console page keeps it awake. A try that became due during the sleep runs right after the server wakes.
- Before every try the rules are checked again: the requester must still be allowed to create resources, and the organization's policy (with its approvals) and quotas must still allow the machine. Otherwise the wait ends with the reason, and the audit log records a denied `resource.create`.
- When the time is over, ASAA Cloud looks once for a machine with this resource's tag before it reports a failure, because the answer to an earlier try may have been lost. This look only reads and never starts a machine. A machine that is found is shown as active. If Oracle cannot be asked, the entry says that a machine may exist; deleting the entry removes it.
- It never creates two machines: before every try it looks for a machine with this resource's tag, and all tries use the same retry token. Oracle documents the token as the way to repeat a request after a timeout or server error without running it twice, and lets it expire after 24 hours, which is why the wait ends then. Oracle does not document how a token behaves after a capacity error in particular; this is tested only against the local stand-in.

If Oracle accepts the machine and ends it again while it starts, that still counts as a failure and is not repeated.

The server log keeps Oracle's own explanation for every refused call, without identifiers, keys, addresses or names.

The times are `capacity-retry` and `capacity-wait` under `asaa.cloud.provisioning.operations` in `application.yml`. Do not raise `capacity-wait` above 24 hours.

## Switching it off

Delete the real resources in ASAA Cloud first. Then set `ASAA_OCI_ENABLED` to `false`. If you switch it off earlier, the resources keep running at Oracle and cannot be controlled from ASAA Cloud until it is on again. To revoke access at once, delete the API key in the Oracle console.
