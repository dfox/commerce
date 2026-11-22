#!/usr/bin/env bash

#generate some janky AI image slop for your products

generate_image() {
  read path
  echo "$path"
}

find "generated-images/prompts" -type f -exec basename {} ';' | while read f
do
  prompt_file="generated-images/prompts/$f"
  image_file="generated-images/images/$f.png"

  if test -f "$image_file"; then
    echo "Skipping: $image_file"
    continue
  else
    prompt=$(<"$prompt_file")

    if [[ -z "$prompt" ]]; then
      echo "Skipping: $image_file"
      continue
    else
      echo "Generating: $image_file: $prompt"
    fi

    json=$(
      cat <<EOF
      {
        "model": "z-image-diffusers",
        "prompt": "$prompt",
        "n": 1,
        "size": "512x512"
      }
EOF
    )

    url=$(curl --json "$json" "http://localhost:8084/v1/images/generations" | jq -r '.data[0].url')

    curl "$url" > "$image_file"
  fi
done
