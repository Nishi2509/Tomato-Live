#!/usr/bin/env python3
"""Keep asking Oracle Cloud for an Always Free Ampere VM until capacity frees up.

Free regions often answer "Out of host capacity" for VM.Standard.A1.Flex. This script retries the
launch every INTERVAL seconds and stops as soon as one instance is created. It only ever creates a
single Always Free instance (A1.Flex within the free 4 OCPU / 24 GB limit) and refuses to run if an
instance with the same name already exists, so it cannot pile up VMs or cost money.

Needs: `pip install oci`, an API key in ~/.oci/config (Oracle console: profile > API keys > Add),
an existing VCN with a public subnet, and an SSH public key.

Usage:  python deploy/oci-retry.py [--ssh-key ~/.ssh/tomato_oci.pub] [--name tomato] [--interval 60]
"""

import argparse
import datetime as dt
import os
import sys
import time

try:
    import oci
except ImportError:
    sys.exit("The Oracle SDK is missing: run  python -m pip install --user oci")

SHAPE = "VM.Standard.A1.Flex"
# Bigger first; 1/6 is the fallback that is more often available. Both are inside the free limit.
SIZES = [(2, 12), (1, 6)]


def log(msg):
    line = f"{dt.datetime.now():%Y-%m-%d %H:%M:%S}  {msg}"
    print(line, flush=True)
    with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "oci-retry.log"), "a", encoding="utf-8") as f:
        f.write(line + "\n")


def pick_public_subnet(net, compartment):
    subnets = [s for s in oci.pagination.list_call_get_all_results(net.list_subnets, compartment).data
               if s.lifecycle_state == "AVAILABLE" and not s.prohibit_public_ip_on_vnic]
    if not subnets:
        sys.exit("No public subnet found. Create the VCN first (Networking > Virtual cloud networks > "
                 "VCN wizard > 'Create VCN with Internet Connectivity').")
    subnets.sort(key=lambda s: ("public" not in (s.display_name or "").lower(), s.display_name or ""))
    return subnets[0]


def pick_image(compute, compartment):
    images = compute.list_images(
        compartment, operating_system="Canonical Ubuntu", operating_system_version="24.04",
        shape=SHAPE, sort_by="TIMECREATED", sort_order="DESC").data
    images = [i for i in images if "Minimal" not in (i.display_name or "")]
    if not images:
        sys.exit("No Ubuntu 24.04 image for A1.Flex found in this region.")
    return images[0]


def public_ip(compute, net, compartment, instance_id):
    for att in compute.list_vnic_attachments(compartment, instance_id=instance_id).data:
        vnic = net.get_vnic(att.vnic_id).data
        if vnic.public_ip:
            return vnic.public_ip
    return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--ssh-key", default=os.path.expanduser("~/.ssh/tomato_oci.pub"))
    ap.add_argument("--name", default="tomato")
    ap.add_argument("--interval", type=int, default=60, help="seconds between rounds (keep >= 60)")
    ap.add_argument("--profile", default="DEFAULT")
    args = ap.parse_args()

    config = oci.config.from_file(profile_name=args.profile)
    oci.config.validate_config(config)
    compartment = config["tenancy"]  # root compartment
    with open(os.path.expanduser(args.ssh_key), encoding="utf-8") as f:
        ssh_pub = f.read().strip()

    identity = oci.identity.IdentityClient(config)
    compute = oci.core.ComputeClient(config)
    net = oci.core.VirtualNetworkClient(config)

    existing = [i for i in oci.pagination.list_call_get_all_results(
        compute.list_instances, compartment, display_name=args.name).data
        if i.lifecycle_state not in ("TERMINATED", "TERMINATING")]
    if existing:
        sys.exit(f"An instance named '{args.name}' already exists ({existing[0].lifecycle_state}). Nothing to do.")

    ads = [a.name for a in identity.list_availability_domains(compartment).data]
    subnet = pick_public_subnet(net, compartment)
    image = pick_image(compute, compartment)
    log(f"region={config['region']} ADs={ads} subnet={subnet.display_name} image={image.display_name}")
    log(f"Trying {SHAPE} sizes {SIZES} every {args.interval}s. Leave this window open; Ctrl+C stops.")

    attempt = 0
    wait = args.interval
    net_error = False
    while True:
        attempt += 1
        if net_error:
            # A launch may have reached Oracle before the connection dropped: never launch a second VM.
            try:
                found = [i for i in oci.pagination.list_call_get_all_results(
                    compute.list_instances, compartment, display_name=args.name).data
                    if i.lifecycle_state not in ("TERMINATED", "TERMINATING")]
            except (oci.exceptions.RequestException, oci.exceptions.ConnectTimeout) as e:
                log(f"attempt {attempt}: network still down ({type(e).__name__}), waiting {args.interval}s")
                time.sleep(args.interval)
                continue
            if found:
                log(f"SUCCESS: instance '{args.name}' exists ({found[0].lifecycle_state}) after a network error. Check it in the console.")
                print("\a")
                return
            net_error = False
        for ad in ads:
            for ocpus, mem in SIZES:
                details = oci.core.models.LaunchInstanceDetails(
                    compartment_id=compartment,
                    availability_domain=ad,
                    display_name=args.name,
                    shape=SHAPE,
                    shape_config=oci.core.models.LaunchInstanceShapeConfigDetails(ocpus=ocpus, memory_in_gbs=mem),
                    source_details=oci.core.models.InstanceSourceViaImageDetails(image_id=image.id),
                    create_vnic_details=oci.core.models.CreateVnicDetails(subnet_id=subnet.id, assign_public_ip=True),
                    metadata={"ssh_authorized_keys": ssh_pub},
                )
                try:
                    inst = compute.launch_instance(details).data
                except oci.exceptions.ServiceError as e:
                    text = f"{e.status} {e.code}: {e.message}"
                    if e.status == 500 or "capacity" in (e.message or "").lower():
                        log(f"attempt {attempt}: {ocpus} OCPU/{mem} GB in {ad}: out of capacity")
                        wait = args.interval
                        continue
                    if e.status == 429:
                        wait = min(wait * 2, 600)
                        log(f"attempt {attempt}: rate limited, slowing down to {wait}s")
                        break
                    if e.code == "LimitExceeded" and (ocpus, mem) != SIZES[-1]:
                        log(f"attempt {attempt}: {ocpus}/{mem} is over a limit, trying smaller")
                        continue
                    sys.exit(f"Stopping on an unexpected error (not a capacity problem): {text}")
                except (oci.exceptions.RequestException, oci.exceptions.ConnectTimeout) as e:
                    log(f"attempt {attempt}: network error ({type(e).__name__}), will retry")
                    net_error = True
                    break
                log(f"LAUNCHED {inst.id} with {ocpus} OCPU/{mem} GB. Waiting for RUNNING...")
                oci.wait_until(compute, compute.get_instance(inst.id), "lifecycle_state", "RUNNING", max_wait_seconds=900)
                ip = public_ip(compute, net, compartment, inst.id)
                log(f"SUCCESS: instance '{args.name}' is RUNNING. Public IP: {ip}")
                log(f"Connect with:  ssh -i ~/.ssh/tomato_oci ubuntu@{ip}")
                print("\a")
                return
            if net_error:
                break
        time.sleep(wait)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        log("Stopped by the user.")
