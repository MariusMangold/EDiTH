# EDiTH sync server

Keeps the latest EDiTH plan so that one device can upload it and others can download it. It is a single file, [edith_sync.py](edith_sync.py), and needs only Flask.

- Devices that use the same access code share one plan. Different codes keep separate plans.
- Uploading replaces the whole plan. If somebody else has uploaded since your last sync, EDiTH asks before overwriting.
- The server keeps the last 20 versions of each plan.

## Set up on PythonAnywhere

Replace `YOURNAME` with your PythonAnywhere user name.

1. **Upload the file.** On the **Files** tab, create the directory `edith-sync` in your home directory and upload `edith_sync.py` into it.
2. **Create the web app.** On the **Web** tab, choose **Add a new web app**, then **Manual configuration** and a Python version, 3.10 or newer. A free account allows one web app. If you already have one, see [below](#next-to-an-existing-web-app).
3. **Edit the WSGI file.** On the **Web** tab, open the *WSGI configuration file*, replace its whole content with this, and save:

   ```python
   import sys

   sys.path.insert(0, "/home/YOURNAME/edith-sync")
   from edith_sync import app as application
   ```

4. **Turn on Force HTTPS** on the **Web** tab, then press **Reload**.
5. **Check it.** `https://YOURNAME.pythonanywhere.com/` should show *EDiTH sync server is running.* If it does not, open the error log on the **Web** tab. `No module named 'flask'` means that this Python version lacks Flask: run `pip3.10 install --user flask` in a Bash console, with your web app's Python version, and reload.
6. **Create an access code.** In a Bash console, run the command below. It prints the code to enter on every device.

   ```bash
   python3 ~/edith-sync/edith_sync.py add-code lab
   ```

If the console's Python has no Flask, use the web app's version instead, for example `python3.10`.

A free web app expires unless you extend it on the **Web** tab. The tab shows the current date and the button for it.

### Next to an existing web app

Keep your WSGI file and add this at its end. The server address in EDiTH is then `YOURNAME.pythonanywhere.com/edith`.

```python
sys.path.insert(0, "/home/YOURNAME/edith-sync")
from edith_sync import app as edith_sync
from werkzeug.middleware.dispatcher import DispatcherMiddleware

application = DispatcherMiddleware(application, {"/edith": edith_sync})
```

## Set up each device

In EDiTH 1.5 or later, open **Settings → Sync**, replace the default server address and access code with yours, enter your name, and tap **Save and test connection**. Then use **Upload** and **Download** at the bottom of the planner.

## Manage plans and codes

Run these in a Bash console on PythonAnywhere. Changes apply immediately.

```bash
cd ~/edith-sync
python3 edith_sync.py codes            # show the access codes
python3 edith_sync.py remove-code lab  # revoke a code, for example after losing a phone
python3 edith_sync.py add-code lab     # create a new code for the same plan
python3 edith_sync.py history lab      # list the stored versions
python3 edith_sync.py restore lab 12   # make version 12 the latest plan again
```

Plans and codes are stored in `edith_sync_data/plans.sqlite3` next to the script. Never publish that file.

## Run it locally

```powershell
pip install flask
cd server
python -m unittest
python edith_sync.py add-code test
python -m flask --app edith_sync run
```

A debug build of EDiTH in the Android emulator reaches this server at `http://10.0.2.2:5000`. Release builds accept only HTTPS.
