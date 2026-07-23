#!/usr/bin/env bash

# Exit immediately if any command fails
set -e

# Define log and backup folders
LOG_DIR="logs"
mkdir -p "$LOG_DIR"

TIMESTAMP=$(date +%Y%m%d_%H%M%S)
BACKUP_FILE="${LOG_DIR}/railway_backup_${TIMESTAMP}.json"
DIFF_REPORT="${LOG_DIR}/railway_diff_report_${TIMESTAMP}.txt"
ROLLBACK_SCRIPT="${LOG_DIR}/rollback_railway_config_${TIMESTAMP}.sh"

# Color Codes for Terminal Output
GREEN='\033[0;32m'
RED='\033[0;31m'
YELLOW='\033[0;33m'
BLUE='\033[0;34m'
CYAN='\033[0;36m'
NC='\033[0m' # No Color

echo -e "${CYAN}====================================================${NC}"
echo -e "${CYAN}🚀 Railway Variable Configuration & Deployment Safety Script${NC}"
echo -e "${CYAN}====================================================${NC}"

# Ensure Railway CLI is installed
if ! command -v railway &> /dev/null; then
    echo -e "${RED}Error: Railway CLI is not installed on this system.${NC}"
    echo -e "Please install it using: npm install -g @railway/cli"
    exit 1
fi

# Ensure .env_production exists
if [ ! -f ".env_production" ]; then
    echo -e "${RED}Error: .env_production file not found at the root of the project.${NC}"
    echo -e "Please create it using the template provided in your issues or memory files."
    exit 1
fi

echo -e "${BLUE}[Step 1/5] Backing up current production Railway variables...${NC}"
# Fetch current variables in JSON format
if ! railway variables --json > "$BACKUP_FILE" 2>/dev/null; then
    echo -e "${RED}Error: Failed to fetch environment variables from Railway.${NC}"
    echo -e "Make sure you are logged in (${YELLOW}railway login${NC}) and the project is linked (${YELLOW}railway link${NC})."
    # Clean up empty backup file if any
    rm -f "$BACKUP_FILE"
    exit 1
fi

echo -e "${GREEN}✓ Production variables backed up successfully to: ${BACKUP_FILE}${NC}"

echo -e "${BLUE}[Step 2/5] Comparing .env_production with current Railway state...${NC}"

# Run robust Python orchestrator for comparison and safety checks
python3 scripts/manage_railway_env.py \
    --env ".env_production" \
    --backup "$BACKUP_FILE" \
    --diff "$DIFF_REPORT" \
    --rollback "$ROLLBACK_SCRIPT" \
    --timestamp "$TIMESTAMP"

echo -e "\n${BLUE}[Step 3/5] Requesting Release Approval...${NC}"
echo -e "${YELLOW}⚠️  WARNING: Applying these changes will overwrite values in the PRODUCTION database/auth services!${NC}"

# Ask for explicit confirmation before making changes
read -p "Do you approve this release plan and want to apply changes to Railway? (Type 'yes' to proceed, 'no' to abort): " APPROVAL

if [ "$APPROVAL" != "yes" ]; then
    echo -e "${RED}Release aborted by user. Zero changes were applied to Railway.${NC}"
    exit 0
fi

echo -e "\n${GREEN}✓ Release Approved! Setting variables on Railway...${NC}"
echo -e "${BLUE}[Step 4/5] Syncing variables with Railway...${NC}"

# Sync local variables with Railway using the robust Python orchestrator
python3 scripts/manage_railway_env.py \
    --env ".env_production" \
    --backup "$BACKUP_FILE" \
    --sync

echo -e "\n${GREEN}✓ Environment variables successfully synced with Railway!${NC}"

echo -e "\n${BLUE}[Step 5/5] Initiating Post-Deployment Verification Check...${NC}"
echo -e "We will stream the live deployment logs in a moment."
echo -e "You can press ${YELLOW}ctrl+c${NC} at any time to exit the logs stream."
echo -e "Run ${YELLOW}railway logs${NC} manually if you want to inspect them further."
echo -e "Run ${YELLOW}logs/rollback_railway_config_${TIMESTAMP}.sh${NC} if you need to rollback immediately!"
echo -e "${CYAN}====================================================${NC}"

# Fetch logs
railway logs
