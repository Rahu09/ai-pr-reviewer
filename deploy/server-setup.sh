#!/usr/bin/env bash
# First-time setup of a fresh Ubuntu LTS server (docs/deployment.md §7). Run it once, as root or with sudo, from the
# admin account you log in with. Safe to run again.
#   sudo bash server-setup.sh
set -euo pipefail

app_dir=/opt/ai-pr-reviewer
admin="${SUDO_USER:-root}"
admin_home="$(getent passwd "$admin" | cut -d: -f6)"

[[ $EUID -eq 0 ]] || { echo "run it with sudo" >&2; exit 1; }
# Password login is switched off below. Without a working key that would lock everybody out.
[[ -s "$admin_home/.ssh/authorized_keys" ]] || { echo "no SSH key in $admin_home/.ssh/authorized_keys: add one first" >&2; exit 1; }

echo "== packages and automatic security updates"
export DEBIAN_FRONTEND=noninteractive
apt-get update -q
apt-get install -qy ca-certificates curl cron unattended-upgrades
printf 'APT::Periodic::Update-Package-Lists "1";\nAPT::Periodic::Unattended-Upgrade "1";\n' > /etc/apt/apt.conf.d/20auto-upgrades

echo "== firewall: 22, 80 and 443"
if [[ -f /etc/iptables/rules.v4 ]]; then
	# Oracle's Ubuntu images ship their own iptables rules that reject everything but SSH, and ufw conflicts with them.
	# Before Docker is installed, so its generated rules are not saved as ours.
	for port in 80 443; do
		iptables -C INPUT -p tcp --dport "$port" -j ACCEPT 2> /dev/null || iptables -I INPUT 1 -p tcp --dport "$port" -j ACCEPT
		grep -q -- "--dport $port -j ACCEPT" /etc/iptables/rules.v4 \
			|| sed -i "0,/^-A INPUT/s//-A INPUT -p tcp --dport $port -j ACCEPT\n-A INPUT/" /etc/iptables/rules.v4
	done
else
	apt-get install -qy ufw
	ufw allow 22/tcp
	ufw allow 80/tcp
	ufw allow 443/tcp
	ufw --force enable
fi

echo "== Docker Engine and the Compose plugin, from Docker's own apt repository"
if ! command -v docker > /dev/null; then
	install -m 0755 -d /etc/apt/keyrings
	curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
	chmod a+r /etc/apt/keyrings/docker.asc
	echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo "$VERSION_CODENAME") stable" \
		> /etc/apt/sources.list.d/docker.list
	apt-get update -q
	apt-get install -qy docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
fi
systemctl enable --now docker cron

echo "== the deploy user"
# Membership in "docker" is as good as root on this machine, so this account has one use and key-only login.
id deploy > /dev/null 2>&1 || useradd --create-home --shell /bin/bash deploy
usermod -aG docker deploy
install -d -o deploy -g deploy -m 700 /home/deploy/.ssh
# You can log in as deploy with the admin key. The key for GitHub Actions is added by hand (docs/deployment.md §7).
touch /home/deploy/.ssh/authorized_keys
while IFS= read -r key; do
	# Cloud images may put a "command=..." in front of root's key; keep only the key itself.
	key="$(grep -oE '(ssh-(ed25519|rsa)|ecdsa-sha2-nistp[0-9]+) .*' <<< "$key" || true)"
	[[ -z "$key" ]] || grep -qxF "$key" /home/deploy/.ssh/authorized_keys || echo "$key" >> /home/deploy/.ssh/authorized_keys
done < "$admin_home/.ssh/authorized_keys"
chown deploy:deploy /home/deploy/.ssh/authorized_keys
chmod 600 /home/deploy/.ssh/authorized_keys

echo "== SSH: keys only"
# sshd uses the first value it reads, and 00- is read before the cloud image's own files.
cat > /etc/ssh/sshd_config.d/00-hardening.conf <<'CONF'
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin prohibit-password
CONF
# Ubuntu starts sshd on demand: it may not be running yet (web console), and then this folder doesn't exist.
mkdir -p /run/sshd
sshd -t
systemctl try-reload-or-restart ssh

echo "== folders and the nightly backup (02:15 server time)"
install -d -o deploy -g deploy -m 750 "$app_dir"
install -d -o deploy -g deploy -m 700 "$app_dir/secrets" "$app_dir/backups"
# "bash": the scripts arrive from a git checkout without the executable bit.
echo "15 2 * * * deploy bash $app_dir/backup.sh >> $app_dir/backups/backup.log 2>&1" > /etc/cron.d/ai-pr-reviewer
chmod 644 /etc/cron.d/ai-pr-reviewer

echo "Done. Next: .env and secrets/github-app.pem in $app_dir (docs/deployment.md §7)."
