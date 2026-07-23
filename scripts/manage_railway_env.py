#!/usr/bin/env python3
import os
import sys
import json
import re
import argparse
import subprocess

def parse_env_file(filepath):
    """
    Parses a .env file, extracting key-value pairs.
    Handles single-line unquoted, single-quoted, and double-quoted values,
    as well as multiline quoted values (such as standard PEM keys).
    """
    if not os.path.exists(filepath):
        return {}
    with open(filepath, 'r', encoding='utf-8') as f:
        content = f.read()
    
    # Regex to capture KEY = VALUE
    # Group 1: key name
    # Group 2: double-quoted value (supports escaped characters and multiline)
    # Group 3: single-quoted value (supports multiline)
    # Group 4: unquoted value (terminated by newline or comment marker '#')
    pattern = re.compile(
        r'^\s*([A-Za-z0-9_]+)\s*=\s*(?:"([^"\\]*(?:\\.[^"\\]*)*)"|\'([^\'\\]*(?:\\.[^\'\\]*)*)\'|([^\n#]*))',
        re.MULTILINE
    )
    
    env_vars = {}
    for match in pattern.finditer(content):
        key = match.group(1)
        val = match.group(2) or match.group(3) or match.group(4)
        if val is not None:
            if match.group(4) is not None:
                val = val.strip()
            elif match.group(2) is not None:
                # Replace escaped newlines if double-quoted
                val = val.replace('\\n', '\n').replace('\\t', '\t')
            env_vars[key] = val
    return env_vars

def generate_diff_and_rollback(backup_file, env_file, diff_report_path, rollback_script_path, timestamp):
    # Color codes
    GREEN = '\033[0;32m'
    RED = '\033[0;31m'
    YELLOW = '\033[0;33m'
    BLUE = '\033[0;34m'
    CYAN = '\033[0;36m'
    NC = '\033[0m'

    try:
        with open(backup_file, 'r', encoding='utf-8') as f:
            remote_vars = json.load(f)
    except Exception as e:
        print(f"{RED}Error loading remote backup JSON: {e}{NC}")
        sys.exit(1)

    local_vars = parse_env_file(env_file)

    adds = {}
    modifies = {}
    deletes = {}  # Exists remotely but missing locally
    unchanged = {}

    for key, desired_val in local_vars.items():
        if key in remote_vars:
            current_val = remote_vars[key]
            if desired_val != current_val:
                modifies[key] = {"old": current_val, "new": desired_val}
            else:
                unchanged[key] = desired_val
        else:
            adds[key] = desired_val

    for key, current_val in remote_vars.items():
        if key not in local_vars:
            deletes[key] = current_val

    # Write the Diff Report
    with open(diff_report_path, 'w', encoding='utf-8') as f:
        f.write("=== RAILWAY VARIABLE CONFIGURATION DIFF REPORT ===\n\n")
        f.write(f"ADDITIONS ([+]): {len(adds)}\n")
        for k, v in adds.items():
            f.write(f"  + {k}={v}\n")
        
        f.write(f"\nMODIFICATIONS ([~]): {len(modifies)}\n")
        for k, v in modifies.items():
            f.write(f"  ~ {k}: OLD={v['old']} --> NEW={v['new']}\n")
        
        f.write(f"\nEXTRA REMOTES (missing locally) ([?]): {len(deletes)}\n")
        for k, v in deletes.items():
            f.write(f"  ? {k}={v} (Will remain unchanged unless pruned)\n")

    # Write the Rollback Script
    with open(rollback_script_path, 'w', encoding='utf-8') as f:
        f.write("#!/usr/bin/env bash\n")
        f.write(f"# Automated Rollback Script generated on {timestamp}\n")
        f.write("set -e\n")
        f.write("echo 'Starting environment rollback to backup state...'\n")
        
        # Reverse modifications (restore old values)
        for k, v in modifies.items():
            # Escape single quotes for bash safety inside single-quoted strings
            escaped_old_val = v['old'].replace("'", "'\\''")
            f.write(f"railway variables set '{k}={escaped_old_val}' > /dev/null\n")
        
        # Delete new additions
        for k in adds.keys():
            f.write(f"railway variables delete '{k}' > /dev/null\n")
            
        f.write("echo 'Rollback execution completed successfully.'\n")

    os.chmod(rollback_script_path, 0o755)

    # Display Summary
    print(f"\n{CYAN}--- VARIABLE COMPARISON DIFF REPORT ---{NC}")
    if not adds and not modifies:
        print(f"{GREEN}✓ No changes detected! Local environment matches Railway state perfectly.{NC}")
        print(f"{CYAN}---------------------------------------{NC}")
        return

    if adds:
        print(f"\n{GREEN}[+] ADDITIONS ({len(adds)}):{NC}")
        for k, v in adds.items():
            # Clean up print display if multiline
            display_val = v.split('\n')[0] + "..." if '\n' in v else v
            print(f"  {GREEN}+ {k}={display_val}{NC}")

    if modifies:
        print(f"\n{YELLOW}[~] MODIFICATIONS ({len(modifies)}):{NC}")
        for k, v in modifies.items():
            display_old = v['old'].split('\n')[0] + "..." if '\n' in v['old'] else v['old']
            display_new = v['new'].split('\n')[0] + "..." if '\n' in v['new'] else v['new']
            print(f"  {YELLOW}~ {k}:{NC} {RED}{display_old}{NC} --> {GREEN}{display_new}{NC}")

    if deletes:
        print(f"\n{BLUE}[?] REMOTE-ONLY (Will remain untouched) ({len(deletes)}):{NC}")
        for k in deletes.keys():
            print(f"  ? {k}")

    print(f"\n{CYAN}---------------------------------------{NC}")
    print(f"📝 Full Diff Report saved to: {diff_report_path}")
    print(f"🛠️  Emergency Rollback Script generated at: {rollback_script_path}")
    print(f"{CYAN}---------------------------------------{NC}")

def sync_variables_to_railway(env_file, backup_file):
    GREEN = '\033[0;32m'
    RED = '\033[0;31m'
    YELLOW = '\033[0;33m'
    NC = '\033[0m'

    try:
        with open(backup_file, 'r', encoding='utf-8') as f:
            remote_vars = json.load(f)
    except Exception as e:
        print(f"{RED}Error loading remote backup JSON: {e}{NC}")
        sys.exit(1)

    local_vars = parse_env_file(env_file)

    # Identify keys that actually need to be uploaded (additions or modifications)
    keys_to_sync = []
    for key, desired_val in local_vars.items():
        if key not in remote_vars or remote_vars[key] != desired_val:
            keys_to_sync.append(key)

    if not keys_to_sync:
        print(f"{GREEN}No new or modified variables to sync.{NC}")
        return

    print(f"Uploading {len(keys_to_sync)} variables to Railway...")
    for key in keys_to_sync:
        val = local_vars[key]
        print(f"  Uploading: {GREEN}{key}{NC}")
        # Run railway variables set "KEY=VALUE" safely via subprocess list
        try:
            # We pass f"{key}={val}" directly, bypassing any shell interpretation
            subprocess.run(["railway", "variables", "set", f"{key}={val}"], check=True, stdout=subprocess.DEVNULL)
        except subprocess.CalledProcessError as e:
            print(f"{RED}Error: Failed to set variable {key} on Railway. Details: {e}{NC}")
            sys.exit(1)

    print(f"\n{GREEN}✓ All variables synced with Railway successfully!{NC}")

def main():
    parser = argparse.ArgumentParser(description="Railway Environment Variables Manager")
    parser.add_argument("--env", required=True, help="Path to local .env_production file")
    parser.add_argument("--backup", required=True, help="Path to backup JSON file")
    parser.add_argument("--diff", help="Path to save diff report")
    parser.add_argument("--rollback", help="Path to save rollback script")
    parser.add_argument("--timestamp", default="now", help="Timestamp for logging")
    parser.add_argument("--sync", action="store_true", help="Sync local environment variables directly to Railway")

    args = parser.parse_args()

    if args.sync:
        sync_variables_to_railway(args.env, args.backup)
    else:
        if not args.diff or not args.rollback:
            parser.error("--diff and --rollback are required when not in --sync mode")
        generate_diff_and_rollback(args.backup, args.env, args.diff, args.rollback, args.timestamp)

if __name__ == "__main__":
    main()
