#!/bin/bash
# Double-click this file in Finder to open the Sync Platform Control Panel.
# It will start the control server on http://localhost:9091 and open it in your browser.

cd "$(dirname "$0")/control"

# Check if control panel is already running
if curl -s http://localhost:9091 > /dev/null 2>&1; then
    open http://localhost:9091
    exit 0
fi

# Start control server
/Users/lxh/.workbuddy/binaries/python/envs/sync-ocr/bin/python control.py &
sleep 3
open http://localhost:9091

echo "Control panel running. Visit http://localhost:9091"
echo "Close this terminal to keep the panel alive, or press Ctrl+C to stop it."
wait
