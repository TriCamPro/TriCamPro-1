export interface AndroidProjectFile {
  path: string;
  name: string;
  category: 'Gradle & Manifest' | 'CameraX & OpenGL' | 'Processing & Watermark' | 'Compose UI' | 'Resources';
  language: 'kotlin' | 'xml' | 'toml' | 'properties' | 'markdown';
  content: string;
  lines: number;
}

const rawModules = import.meta.glob(
  [
    '/app/**/*',
    '/gradle/**/*',
    '/build.gradle.kts',
    '/settings.gradle.kts',
    '/gradle.properties',
    '/gradlew',
    '/gradlew.bat',
  ],
  {
    query: '?raw',
    import: 'default',
    eager: true,
  }
) as Record<string, string>;

function classifyCategory(path: string): AndroidProjectFile['category'] {
  if (
    path.endsWith('.gradle.kts') ||
    path.endsWith('.toml') ||
    path.endsWith('.properties') ||
    path.endsWith('.pro') ||
    path.endsWith('gradlew') ||
    path.endsWith('gradlew.bat') ||
    path.endsWith('AndroidManifest.xml')
  ) {
    return 'Gradle & Manifest';
  }
  if (path.includes('/res/')) {
    return 'Resources';
  }
  if (
    path.includes('/camera/') ||
    path.includes('/viewmodel/') ||
    path.includes('/data/') ||
    path.includes('/model/') ||
    path.endsWith('TriCamApp.kt') ||
    path.endsWith('MainActivity.kt')
  ) {
    return 'CameraX & OpenGL';
  }
  if (path.includes('/processing/')) {
    return 'Processing & Watermark';
  }
  return 'Compose UI';
}

function detectLanguage(path: string): AndroidProjectFile['language'] {
  if (path.endsWith('.kt') || path.endsWith('.kts')) return 'kotlin';
  if (path.endsWith('.xml')) return 'xml';
  if (path.endsWith('.toml')) return 'toml';
  if (path.endsWith('.md')) return 'markdown';
  return 'properties';
}

export const ANDROID_PROJECT_FILES: AndroidProjectFile[] = Object.entries(rawModules)
  .map(([fullPath, content]) => {
    const relativePath = fullPath.replace(/^\/+/, '');
    const parts = relativePath.split('/');
    return {
      path: relativePath,
      name: parts[parts.length - 1],
      category: classifyCategory(relativePath),
      language: detectLanguage(relativePath),
      content,
      lines: content.split('\n').length,
    };
  })
  .sort((a, b) => a.path.localeCompare(b.path));
