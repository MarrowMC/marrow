# pairs.sh <before label> <before.jar> <after label> <after.jar> <first> <last>
# One flight per arm and round, order alternating by round. Set MAX_FPS for capped rounds.
arm() { python -I "$(dirname "$0")/trial.py" "$1" "$2" -Dmarrow.accel.force=true; }
for i in $(seq $5 $6); do
  if [ $((i%2)) = 1 ]; then arm $1$i $2; arm $3$i $4; else arm $3$i $4; arm $1$i $2; fi
done
