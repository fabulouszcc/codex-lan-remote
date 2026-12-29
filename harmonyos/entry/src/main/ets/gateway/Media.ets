import { fileIo, fileUri, picker } from '@kit.CoreFileKit'
import { photoAccessHelper } from '@kit.MediaLibraryKit'
import { image } from '@kit.ImageKit'
import { common } from '@kit.AbilityKit'

export interface Picked { name: string; bytes: ArrayBuffer }

export async function chooseFiles(context: common.UIAbilityContext, pictures: boolean, limit: number): Promise<string[]> {
  if (pictures) {
    const options = new photoAccessHelper.PhotoSelectOptions()
    options.MIMEType = photoAccessHelper.PhotoViewMIMETypes.IMAGE_TYPE
    options.maxSelectNumber = limit
    return (await new photoAccessHelper.PhotoViewPicker().select(options)).photoUris
  }
  const options = new picker.DocumentSelectOptions()
  options.maxSelectNumber = limit
  return new picker.DocumentViewPicker(context).select(options)
}

export async function readPicked(uri: string): Promise<Picked> {
  const name = new fileUri.FileUri(uri).name
  const file = await fileIo.open(uri, fileIo.OpenMode.READ_ONLY)
  try {
    const size = (await fileIo.stat(file.fd)).size
    if (!size || size > 33554432) throw Error('请选择不超过 32 MiB 的非空文件')
    const bytes = new ArrayBuffer(size)
    let count = await fileIo.read(file.fd, bytes)
    while (count < size) {
      const chunk = new ArrayBuffer(Math.min(262144, size - count))
      const got = await fileIo.read(file.fd, chunk)
      if (!got) throw Error('文件读取不完整')
      new Uint8Array(bytes).set(new Uint8Array(chunk, 0, got), count)
      count += got
    }
    return { name: name, bytes: bytes }
  } finally { await fileIo.close(file) }
}

export async function saveAs(context: common.UIAbilityContext, name: string, data: ArrayBuffer): Promise<boolean> {
  const options = new picker.DocumentSaveOptions()
  options.newFileNames = [name.replace(new RegExp('[\\\\/]', 'g'), '_')]
  const uris = await new picker.DocumentViewPicker(context).save(options)
  if (!uris.length) return false
  const file = await fileIo.open(uris[0], fileIo.OpenMode.WRITE_ONLY | fileIo.OpenMode.TRUNC)
  try {
    let count = await fileIo.write(file.fd, data)
    while (count < data.byteLength) {
      const wrote = await fileIo.write(file.fd, data.slice(count, count + 262144))
      if (!wrote) throw Error('文件写入不完整')
      count += wrote
    }
    return true
  } finally { await fileIo.close(file) }
}

export async function decodeImage(data: ArrayBuffer, bound: number): Promise<image.PixelMap> {
  const src = image.createImageSource(data)
  try {
    const size = (await src.getImageInfo()).size
    const scale = Math.min(1, bound / Math.max(size.width, size.height))
    return await src.createPixelMap({ desiredSize: {
      width: Math.max(1, Math.round(size.width * scale)), height: Math.max(1, Math.round(size.height * scale))
    } })
  } finally { await src.release() }
}
