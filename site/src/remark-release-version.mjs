const PLACEHOLDER = /\{\{version\}\}/g;

export default function remarkReleaseVersion({ version }) {
  const visit = (node) => {
    for (const key of ["value", "url"]) {
      if (typeof node[key] === "string") {
        node[key] = node[key].replace(PLACEHOLDER, version);
      }
    }
    node.children?.forEach(visit);
  };
  return visit;
}
