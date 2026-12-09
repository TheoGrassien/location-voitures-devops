// Utilisateur applicatif limité à sa base, comme le ConfigMap mongodb-init de k8s/mongodb.yaml.
db.getSiblingDB("notifications").createUser({
  user: "notifications",
  pwd: process.env.NOTIFICATIONS_DB_PASSWORD,
  roles: [{ role: "readWrite", db: "notifications" }]
});
